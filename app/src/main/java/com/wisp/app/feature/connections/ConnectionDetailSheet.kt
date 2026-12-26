package com.wisp.app.feature.connections

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import kotlinx.coroutines.launch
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
import com.wisp.app.data.AppIdentity
import com.wisp.app.data.SiteDiagnostics
import com.wisp.app.feature.proxy.DefaultProxyPicker
import com.wisp.app.feature.proxy.PersonalRuleSheet
import com.wisp.app.feature.proxy.ruleDraftForDestination
import com.wisp.app.feature.settings.SiteDiagnosisSheet
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatDurationHms
import com.wisp.app.ui.formatTime
import com.wisp.app.ui.kernelTargetName
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.TemporaryRules
import com.wisp.core.policy.parseIpAddress
import kotlinx.coroutines.delay

/**
 * Streamlined connection detail sheet (v1.6.0 observation -> diagnosis -> verify loop):
 * - Displays real kernel facts (source app, actual exit, hit reason, traffic & duration, generation badge)
 * - 1-tap jump to [SiteDiagnosisSheet] carrying this connection's exact domain + appPackage
 * - 1-tap in-place domain temporary exception, permanent rule creation, or app policy adjustment
 * - Keeps low-level technical metadata collapsed on demand without fabricating DNS logs.
 */
@Composable
internal fun FlowSheet(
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
    val profileId = state.runningProfileId ?: index.currentId ?: config?.id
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
    val policyGen = state.policyGeneration(onePkg)
    val beforeEdit = policyGen != null && current.sessionGeneration < policyGen
    val afterEdit = policyGen != null && current.sessionGeneration >= policyGen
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
    val diagnosableHost = remember(current.domain, rawDestHost, current.destination) {
        val candidates = listOfNotNull(
            current.domain.trim().takeIf { it.isNotEmpty() && !TemporaryRules.isFakeIpHost(it) },
            rawDestHost?.takeIf { !TemporaryRules.isFakeIpHost(it) },
            TemporaryRules.extractHost(current.destination)?.takeIf { !TemporaryRules.isFakeIpHost(it) },
        )
        candidates.firstNotNullOfOrNull { SiteDiagnostics.normalizeHost(it) }
    }
    val durationMs = if (current.isActive) {
        (now - current.createdAtMs).coerceAtLeast(0L)
    } else {
        (current.closedAtMs - current.createdAtMs).coerceAtLeast(0L)
    }

    var techExpanded by rememberSaveable(current.id) { mutableStateOf(false) }

    val subtitleParts = buildList {
        if (!current.isActive) add("已结束  ${formatTime(current.closedAtMs)}")
        if (beforeEdit) add("规则调整前建立")
        else if (afterEdit) add("规则调整后新连接")
    }
    SheetHeader(
        title = current.destination,
        subtitle = subtitleParts.takeIf { it.isNotEmpty() }?.joinToString("  "),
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
                        "$prefix  ${appPolicyDisplayLabel(config, configuredAppRaw, scheme, onePkg)}",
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
        val connTopo = remember(config, current.outbound, current.chain, state.activeProxyChains) {
            recordedChainTopology(config, current, state.activeProxyChains)
        }
        if (connTopo != null && connTopo.hops.size > 1) {
            InsetDivider(16.dp)
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                com.wisp.app.feature.proxy.TopologyTrail(topology = connTopo, showHeader = true)
            }
        }
        InsetDivider(16.dp)
        SheetRow(title = "命中原因", value = reason.summary)
        InsetDivider(16.dp)
        SheetRow(
            title = "流量与时长",
            value = "↑ ${formatBytes(current.upload)}  ↓ ${formatBytes(current.download)}\n${formatDurationHms(durationMs)}",
        )
    }

    // Target-level exceptions + direct Site Diagnosis jump (v1.6.0 closed-loop verification)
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
        if ((isLiveRule && chosenHost != null) || (diagnosableHost != null && runProfileId != null)) {
            GroupTitle("诊断与目标分流", horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
            if (isLiveRule && domainHost != null && ipHost != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    ChoiceChip(text = "精确域名", selected = hostKind == 0, onClick = { hostKind = 0 })
                    ChoiceChip(text = "精确 IP", selected = hostKind == 1, onClick = { hostKind = 1 })
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (diagnosableHost != null && runProfileId != null) {
                    ChoiceChip(
                        text = "诊断此网站",
                        selected = true,
                        onClick = {
                            controller.replace(SheetSpec("site-diag-from-conn-${current.id}") { ctl ->
                                SiteDiagnosisSheet(
                                    graph = graph,
                                    profileId = runProfileId,
                                    initialHost = diagnosableHost,
                                    appPackage = onePkg,
                                    controller = ctl,
                                    onSwitchNode = if ((config?.nodes?.size ?: 0) > 1) {
                                        {
                                            controller.replace(SheetSpec("default-proxy") { pickCtl ->
                                                DefaultProxyPicker(graph, runProfileId, pickCtl)
                                            })
                                        }
                                    } else null,
                                )
                            })
                        },
                    )
                }
                if (isLiveRule && chosenHost != null && runProfileId != null) {
                    listOf(
                        Targets.DIRECT to "临时直连",
                        PolicyTargets.PROXY to "临时代理",
                        Targets.REJECT to "临时拒绝",
                    ).forEach { (tgt, label) ->
                        ChoiceChip(
                            text = label,
                            selected = false,
                            onClick = {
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
                            },
                        )
                    }
                }
            }
            if (isLiveRule && runProfileId != null && chosenExact != null) {
                Spacer(Modifier.height(6.dp))
                TemporaryRuleListPanel(graph, runProfileId, config, onlyValue = chosenExact, showTitle = false)
            }
            // 1-tap permanent rule shortcuts for the observed domain/IP (v2.2.0)
            if (draft != null && runProfileId != null) {
                val quickScope = rememberCoroutineScope()
                var quickRuleBusy by remember { mutableStateOf(false) }
                var quickRuleStatus by remember { mutableStateOf<String?>(null) }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf(
                        Targets.DIRECT to "永久直连",
                        PolicyTargets.PROXY to "永久代理",
                        Targets.REJECT to "永久屏蔽",
                    ).forEach { (tgt, lbl) ->
                        ChoiceChip(
                            text = lbl,
                            selected = false,
                            enabled = !quickRuleBusy,
                            onClick = {
                                quickRuleBusy = true
                                quickRuleStatus = null
                                quickScope.launch {
                                    val existing = policyState.global.personalRules.firstOrNull {
                                        it.type == draft.type && it.value.equals(draft.value, ignoreCase = true)
                                    }
                                    val newRule = existing?.copy(target = tgt, enabled = true)
                                        ?: com.wisp.core.policy.PersonalRule(
                                            id = java.util.UUID.randomUUID().toString(),
                                            type = draft.type,
                                            value = draft.value,
                                            target = tgt,
                                            enabled = true,
                                        )
                                    val out = graph.controller.policyCoordinator.upsertPersonalRule(
                                        profileId = runProfileId,
                                        rule = newRule,
                                        scope = PolicyScope.GLOBAL,
                                        first = true,
                                    )
                                    quickRuleBusy = false
                                    quickRuleStatus = if (out.ok) "已添加${lbl}：${draft.value}" else (out.message ?: "添加失败")
                                }
                            },
                        )
                    }
                }
                quickRuleStatus?.let { msg ->
                    Spacer(Modifier.height(5.dp))
                    Text(msg, style = WispType.caption, color = c.accent, modifier = Modifier.padding(start = 4.dp))
                }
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

    // Expandable technical details (collapsed by default; shows only kernel-verified fields)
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
                .joinToString("  ")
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
                    current.domain.isNotBlank() && isFakeDest -> "Fake-IP 映射  ${current.domain}"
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
