package com.wisp.app.feature.proxy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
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
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AttachedNodeResolution
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.policy.SERVICE_FOLLOW
import com.wisp.core.policy.ServiceDefinition
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.policy.ServiceProbeStatus
import com.wisp.core.policy.ServiceRuleResolver
import kotlinx.coroutines.launch

/**
 * Service-Level Routing Center rendered under `代理 → 服务` (v1.10.0).
 * Users control routing by service name (ChatGPT, YouTube, GitHub) without writing YAML.
 */
@Composable
internal fun ServicesSection(
    graph: AppGraph,
    config: WispConfig,
    profileId: String,
    state: RunState,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val policyDataState by graph.policyDataUpdater.state.collectAsStateWithLifecycle()
    val catalog = remember(policyDataState.version, policyDataState.servicesCount) {
        BundledServiceCatalog.data
    }
    val attachedRefs = policyState.policyFor(profileId).attachedNodes
    var query by rememberSaveable(profileId) { mutableStateOf("") }

    Column(Modifier.fillMaxWidth()) {
        WispSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = "搜索服务名称或域名",
            modifier = Modifier.padding(bottom = 10.dp),
        )
        val q = query.trim().lowercase()
        val categories = catalog.categories()
        var shownAny = false
        categories.forEach { cat ->
            val items = catalog.inCategory(cat).filter { def ->
                q.isEmpty() ||
                    def.name.lowercase().contains(q) ||
                    def.id.lowercase().contains(q) ||
                    def.domainSuffixes.any { it.contains(q) } ||
                    def.domains.any { it.contains(q) }
            }
            if (items.isEmpty()) return@forEach
            shownAny = true
            GroupTitle(cat, top = 6.dp, bottom = 6.dp)
            Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                items.forEachIndexed { idx, def ->
                    if (idx > 0) InsetDivider(16.dp)
                    val sp = policyState.servicePolicies[def.id]
                    val active = sp?.isActive == true
                    val targetText = if (active) {
                        policyTargetLabel(config, sp!!.target, attachedRefs, policyState.customGroups)
                    } else "跟随规则"
                    WispRow(
                        title = def.name,
                        subtitle = if (sp?.pinnedOnHome == true) "已钉选到首页" else null,
                        value = targetText,
                        valueColor = if (active) c.accent else c.mid,
                        onClick = {
                            sheets.open(SheetSpec("service-detail-${def.id}") { ctl ->
                                ServiceDetailSheet(
                                    graph = graph,
                                    profileId = profileId,
                                    config = config,
                                    def = def,
                                    state = state,
                                    controller = ctl,
                                )
                            })
                        },
                    )
                }
            }
        }
        if (!shownAny) {
            Panel(padding = PaddingValues(16.dp)) {
                Text("未找到匹配的服务", style = WispType.label, color = c.mid)
            }
        }
    }
}

@Composable
internal fun ServiceDetailSheet(
    graph: AppGraph,
    profileId: String,
    config: WispConfig,
    def: ServiceDefinition,
    state: RunState,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val existing = policyState.servicePolicies[def.id] ?: ServicePolicy(serviceId = def.id)

    var target by rememberSaveable(def.id) { mutableStateOf(existing.target) }
    var includeApps by rememberSaveable(def.id) { mutableStateOf(existing.includeApps) }
    var pinnedOnHome by rememberSaveable(def.id) { mutableStateOf(existing.pinnedOnHome) }
    var customAddText by rememberSaveable(def.id) { mutableStateOf(existing.customAddDomains.joinToString("\n")) }
    var disabledDefaults by remember(def.id) { mutableStateOf(existing.disabledDefaultDomains) }
    var showTargetPicker by rememberSaveable(def.id) { mutableStateOf(false) }
    var showUnderlying by rememberSaveable(def.id) { mutableStateOf(false) }
    var probing by remember { mutableStateOf(false) }
    var probeStatusText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val attachedRefs = policyState.policyFor(profileId).attachedNodes
    val attachedRes = rememberAttachedResolution(graph, profileId, attachedRefs) ?: AttachedNodeResolution()
    val options = remember(config, attachedRes, policyState.customGroups) {
        policyTargetOptions(
            config = config,
            includeFollow = true,
            includeReject = true,
            attachedNodes = attachedRes,
            customGroups = policyState.customGroups,
        )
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
            value = policyTargetLabel(config, target, attachedRefs, policyState.customGroups),
            trailing = { com.wisp.app.ui.Chevron() },
            onClick = { showTargetPicker = true },
        )
        if (def.androidPackages.isNotEmpty()) {
            InsetDivider(16.dp)
            ToggleRow(
                title = "同时匹配对应应用",
                subtitle = "包含 ${def.androidPackages.size} 个官方客户端包名",
                checked = includeApps,
                onChange = { includeApps = it },
            )
        }
        InsetDivider(16.dp)
        ToggleRow(
            title = "钉选到首页",
            subtitle = "在首页快捷切换此服务线路",
            checked = pinnedOnHome,
            onChange = { pinnedOnHome = it },
        )
    }

    val connected = state.phase == ConnPhase.CONNECTED && state.runningProfileId == profileId
    if (def.probeUrl.isNotBlank()) {
        Spacer(Modifier.height(10.dp))
        SheetPanel {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("当前出口可达性", style = WispType.bodyStrong, color = c.ink)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        probeStatusText ?: if (connected) "经当前活跃代理节点实测" else "连接代理后可实测连通性",
                        style = WispType.caption,
                        color = c.mid,
                    )
                }
                if (probing) {
                    SmallSpinner(color = c.accent, size = 18.dp)
                } else {
                    RowAction(
                        text = "实测",
                        enabled = connected,
                        onClick = {
                            val fallbackActive = graph.controller.activeProxyForDiagnostics()
                            // Prefer probing the service's chosen node/group when active in the live kernel.
                            var probeTag: String? = null
                            var probeProfileId = profileId
                            var probeNodeId: String? = null
                            var probeLabel: String? = null
                            when {
                                target.startsWith("NODE:") -> {
                                    val tag = target.removePrefix("NODE:")
                                    probeTag = tag
                                    probeNodeId = tag
                                    probeLabel = policyTargetLabel(config, target, attachedRefs, policyState.customGroups)
                                }
                                target.startsWith("GROUP:") -> {
                                    val gid = target.removePrefix("GROUP:")
                                    val selected = state.groups.firstOrNull { it.tag == gid }?.selected
                                    if (!selected.isNullOrBlank() && selected != "direct" && selected != "block") {
                                        val member = state.activeCustomGroups.byId(gid)?.members?.firstOrNull { it.outboundTag == selected }
                                        probeTag = selected
                                        probeProfileId = member?.sourceProfileId ?: profileId
                                        probeNodeId = member?.sourceNodeId ?: selected
                                        probeLabel = member?.node?.name ?: config.nodes.firstOrNull { it.id == selected }?.name ?: selected
                                    }
                                }
                            }
                            if (probeTag == null || probeNodeId == null) {
                                val act = fallbackActive ?: return@RowAction
                                probeTag = act.nodeId
                                probeProfileId = profileId
                                probeNodeId = act.nodeId
                                probeLabel = act.name
                            }
                            val finalTag = probeTag
                            val finalProfile = probeProfileId
                            val finalNode = probeNodeId
                            val finalLabel = probeLabel ?: finalNode
                            probing = true
                            probeStatusText = "正在经 $finalLabel 检测…"
                            scope.launch {
                                val st = graph.nodeDiagnosticsEngine.probeServiceForNode(
                                    profileId = finalProfile,
                                    nodeId = finalNode,
                                    outboundTag = finalTag,
                                    serviceKey = def.id,
                                    url = def.probeUrl,
                                )
                                probeStatusText = when (st) {
                                    ServiceProbeStatus.REACHABLE -> "$finalLabel 访问正常"
                                    ServiceProbeStatus.RESTRICTED -> "$finalLabel 访问受限或触发验证"
                                    ServiceProbeStatus.UNREACHABLE -> "$finalLabel 无响应"
                                }
                                probing = false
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

    PrimaryButton(
        text = if (busy) "正在应用…" else "保存设置",
        enabled = !busy,
        onClick = {
            busy = true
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
                graph.controller.customRouting.saveServicePolicy(next)
                busy = false
                controller.close()
            }
        },
        modifier = Modifier.padding(top = 16.dp),
    )

    if (existing.isActive || existing.customAddDomains.isNotEmpty() || existing.disabledDefaultDomains.isNotEmpty()) {
        LaterButton(
            text = "恢复跟随默认规则",
            onClick = {
                busy = true
                scope.launch {
                    graph.controller.customRouting.resetServicePolicy(def.id)
                    busy = false
                    controller.close()
                }
            },
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    SheetHint("服务规则目录随内置分流数据支持在线热更新")
}
