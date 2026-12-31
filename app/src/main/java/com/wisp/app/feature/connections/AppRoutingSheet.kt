package com.wisp.app.feature.connections

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppIdentity
import com.wisp.app.data.AppSettings
import com.wisp.app.feature.proxy.policyTargetOptions
import com.wisp.app.feature.proxy.rememberAttachedResolution
import com.wisp.app.feature.settings.PerAppSheet
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.CloseButton
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.IssueRow
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispType
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Crisp density-aware app icon with a calm monochrome placeholder while loading or missing. */
@Composable
internal fun AppIconBadge(
    icon: ImageBitmap?,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    fallback: ImageVector = WispIcons.AppIcon,
) {
    val c = LocalWispColors.current
    val radius = (size.value * 0.27f).dp.coerceIn(6.dp, 12.dp)
    val shape = RoundedCornerShape(radius)
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            modifier = modifier.size(size).clip(shape),
        )
    } else {
        Box(
            modifier = modifier
                .size(size)
                .clip(shape)
                .background(c.track)
                .border(0.5.dp, c.cardBorder, shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                fallback,
                contentDescription = null,
                tint = c.mid,
                modifier = Modifier.size(size * 0.56f),
            )
        }
    }
}

/**
 * Per-app detail, two-tier in-place routing override and post-change verification sheet
 * (PRD §3.9, §3.10, CONTRACT §14, §15). Stays open across soft reloads so new flows verify in place.
 */
@Composable
internal fun AppRoutingSheet(
    graph: AppGraph,
    packageName: String,
    sourceId: String?,
    controller: SheetController,
    onOpenFlow: (ConnectionUi) -> Unit,
    onOpenInspector: ((String) -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val state by graph.controller.state.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val currentConfig by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val tempItems by graph.temporaryRuleStore.items.collectAsStateWithLifecycle()
    val allActive by graph.connections.allActive.collectAsStateWithLifecycle()
    val recentClosed by graph.connections.recentClosed.collectAsStateWithLifecycle()

    val targetProfileId = sourceId
    if (targetProfileId == null || index.currentId != targetProfileId ||
        (state.runningProfileId != null && state.runningProfileId != targetProfileId)
    ) {
        LaunchedEffect(sourceId) { controller.closeIfTop("app-$packageName") }
        return
    }
    val config = currentConfig?.takeIf { it.id == targetProfileId } ?: return
    val attachedRefs = policyState.policyFor(targetProfileId).attachedNodes
    val attachedRes = rememberAttachedResolution(graph, targetProfileId, attachedRefs) ?: com.wisp.core.policy.AttachedNodeResolution()
    val displayNodes = if (state.phase == ConnPhase.CONNECTED && state.activeMode == ProxyMode.RULE) {
        state.activeAttachedNodes
    } else attachedRes
    val displayConfig = remember(config, displayNodes) {
        com.wisp.core.policy.AttachedNodeResolver.injectOutbounds(config, displayNodes)
    }
    val scheme = state.appliedPolicy?.scheme
        ?: index.profiles.firstOrNull { it.id == targetProfileId }?.scheme
    val (configuredRaw, configuredScope) = remember(policyState, targetProfileId, packageName) {
        policyState.effectiveAppPolicy(targetProfileId, packageName)
    }
    val globalRaw = policyState.global.appPolicies[packageName]
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    var identity by remember(packageName) {
        mutableStateOf(graph.appLabels.cachedIdentities(listOf(packageName))[packageName] ?: AppIdentity(packageName, packageName, null))
    }
    LaunchedEffect(packageName) {
        identity = graph.appLabels.resolveIdentities(listOf(packageName))[packageName]
            ?: AppIdentity(packageName, packageName, null)
    }

    val customRuleSetNames = remember(policyState.customRuleSets) {
        policyState.customRuleSets.associate { it.id to it.name }
    }
    val appConns = remember(allActive, recentClosed, packageName) {
        (allActive + recentClosed).filter { singleAppPackage(it) == packageName }
    }
    val activeAppConns = remember(appConns) { appConns.filter { it.isActive } }
    val appliedGen = state.policyGeneration(packageName)
    val labels = remember(identity) { mapOf(packageName to identity.label) }
    val verification = remember(
        packageName, displayConfig, configuredRaw, scheme, targetProfileId, state, appConns, appliedGen, supported, labels,
    ) {
        verifyAppRouting(
            packageName = packageName,
            config = displayConfig,
            configuredRaw = configuredRaw,
            scheme = scheme,
            targetProfileId = targetProfileId,
            runningProfileId = state.runningProfileId,
            phase = state.phase,
            activeMode = state.activeMode,
            selectedMode = state.mode,
            appliedPolicy = state.appliedPolicy,
            appliedEffective = state.appliedEffective,
            desiredEffective = state.desiredEffective,
            policyDirty = state.policyDirty,
            appRoutingSupported = supported,
            appConnections = appConns,
            appliedGen = appliedGen,
            labels = labels,
        )
    }

    var picking by rememberSaveable(packageName) { mutableStateOf(false) }
    var chosenScope by rememberSaveable(packageName, configuredScope) {
        mutableStateOf(configuredScope ?: PolicyScope.GLOBAL)
    }
    var busy by remember { mutableStateOf(false) }
    var opError by remember { mutableStateOf<String?>(null) }
    var tempBusy by remember { mutableStateOf(false) }
    var tempDurationIdx by rememberSaveable(packageName) { mutableStateOf(0) } // 0: 15m, 1: 1h, 2: session
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(tempItems, packageName) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(30_000L)
        }
    }
    val activeTempRule = remember(tempItems, targetProfileId, packageName, nowMs) {
        graph.temporaryRuleStore.activeFor(targetProfileId, nowMs)
            .firstOrNull { it.isAppRule && it.value == packageName }
    }
    val liveRuleMode = state.phase == ConnPhase.CONNECTED &&
        state.runningProfileId == targetProfileId &&
        (state.activeMode ?: state.mode) == ProxyMode.RULE
    var preChangeExpanded by rememberSaveable(packageName) { mutableStateOf(false) }
    var infoExpanded by rememberSaveable(packageName) { mutableStateOf(false) }
    var confirmExclude by remember { mutableStateOf(false) }

    val options = remember(com.wisp.app.ui.LocalAppStrings.current.isEnglish, config, configuredRaw, attachedRes, policyState.customGroups, policyState.proxyChains) {
        val raw = policyTargetOptions(
            config, includeFollow = true, includeReject = false,
            attachedNodes = attachedRes, customGroups = policyState.customGroups,
            proxyChains = policyState.proxyChains,
        )
        if (config.nodes.size <= 1 && config.groups.size <= 1 &&
            attachedRes.resolved.isEmpty() && policyState.customGroups.none { it.enabled } &&
            policyState.proxyChains.none { it.enabled }
        ) {
            raw.filter {
                it.raw == APP_FOLLOW || it.raw == Targets.DIRECT || it.raw == PolicyTargets.PROXY || it.raw == configuredRaw
            }
        } else raw
    }
    val smartDirect = remember(scheme, packageName) {
        Scheme.normalize(scheme) == Scheme.SMART && packageName in PolicyEngine.smartDirectApps
    }

    fun applyTarget(raw: String?, targetScope: PolicyScope) {
        if (busy) return
        busy = true
        opError = null
        scope.launch {
            val res = graph.controller.policyCoordinator.setAppPolicy(
                profileId = targetProfileId,
                packageName = packageName,
                rawTarget = raw,
                scope = targetScope,
                shownConfig = config,
                requireCurrent = true,
            )
            busy = false
            if (res.ok) {
                picking = false
                val appliedGen = res.appliedGeneration
                if (appliedGen != null) {
                    val expectedRaw = raw ?: "FOLLOW"
                    val expectedLbl = if (raw == null) "跟随规则" else com.wisp.app.feature.proxy.policyTargetLabel(displayConfig, raw, attachedRefs, policyState.customGroups, policyState.proxyChains)
                    graph.controller.verificationTracker.watchApp(
                        profileId = targetProfileId,
                        packageName = packageName,
                        appLabel = identity.label,
                        expectedRawTarget = expectedRaw,
                        expectedLabel = expectedLbl,
                        appliedGen = appliedGen,
                    )
                }
            } else {
                opError = res.message ?: "修改失败"
            }
        }
    }

    // Header: crisp app icon + name + scope badge + circular close button.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 2.dp, bottom = 12.dp),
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
                if (configuredScope != null) {
                    Spacer(Modifier.width(8.dp))
                    StatusPill(
                        text = if (configuredScope == PolicyScope.GLOBAL) "通用" else "当前配置",
                        tone = if (configuredScope == PolicyScope.GLOBAL) StatusTone.ACCENT else StatusTone.NEUTRAL,
                    )
                }
            }
            if (verification.postChangeConnections.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                val activeCnt = verification.postChangeConnections.count { it.isActive }
                val sub = when {
                    activeCnt > 0 -> "$activeCnt 条活动连接"
                    else -> "最近 ${verification.postChangeConnections.size} 条连接"
                }
                Text(sub, style = WispType.caption, color = c.mid, maxLines = 1)
            }
        }
        CloseButton(onClick = { controller.close() })
    }

    // ---- Policy & Verification panel: silent when healthy, explicit single reason when divergent.
    SheetPanel {
        val canEdit = supported && !busy
        SheetRow(
            title = "应用分流",
            value = if (busy) "正在应用…" else verification.configuredLabel,
            trailing = {
                when {
                    busy -> SmallSpinner(size = 16.dp)
                    canEdit -> Icon(
                        if (picking) WispIcons.ChevronUp else WispIcons.ChevronDown,
                        contentDescription = if (picking) "收起策略选项" else "选择应用分流策略",
                        tint = c.mid,
                        modifier = Modifier.size(16.dp),
                    )
                }
            },
            onClick = if (canEdit) ({ picking = !picking; opError = null }) else null,
        )

        if (picking && canEdit) {
            InsetDivider(16.dp)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                WispSegment(
                    options = listOf("通用", "仅当前配置"),
                    selectedIndex = if (chosenScope == PolicyScope.GLOBAL) 0 else 1,
                    onSelect = { chosenScope = if (it == 0) PolicyScope.GLOBAL else PolicyScope.PROFILE },
                )
            }
            val currentChoice = configuredRaw ?: APP_FOLLOW
            options.forEach { option ->
                InsetDivider(16.dp)
                val profileOnly = option.raw != APP_FOLLOW && !PolicyTargets.isGlobalAllowed(option.raw)
                val sub = when {
                    option.raw == APP_FOLLOW && smartDirect -> "智能分流 直连"
                    option.raw == APP_FOLLOW && chosenScope == PolicyScope.PROFILE && globalRaw != null -> "仅当前配置取消通用覆盖"
                    option.raw == APP_FOLLOW -> null
                    profileOnly && chosenScope == PolicyScope.GLOBAL -> listOfNotNull(option.sub, "仅当前配置生效").joinToString("  ")
                    else -> option.sub
                }
                SheetRow(
                    title = option.label,
                    subtitle = sub,
                    checked = currentChoice == option.raw && (configuredScope == null || configuredScope == chosenScope || profileOnly),
                    onClick = {
                        val next = option.raw.takeUnless { it == APP_FOLLOW }
                        val effectiveScope = if (profileOnly) PolicyScope.PROFILE else chosenScope
                        if (next == configuredRaw && effectiveScope == configuredScope) picking = false
                        else applyTarget(next, effectiveScope)
                    },
                )
            }
        }

        // Verification readouts: distinguish configured vs effective vs new-connection exit only as needed.
        if (verification.hasAnomaly) {
            if (verification.effectiveLabel != verification.configuredLabel) {
                InsetDivider(16.dp)
                SheetRow(title = "实际生效", value = verification.effectiveLabel)
            }
            if (!verification.newExitSummary.isEmpty) {
                InsetDivider(16.dp)
                SheetRow(
                    title = if (appliedGen != null) "新连接出口" else "当前出口",
                    value = verification.newExitSummary.label,
                )
            }
            val issue = verification.issue!!
            InsetDivider(16.dp)
            IssueRow(
                text = issue.reason,
                actionLabel = when (issue.action) {
                    RoutingIssueAction.RELOAD_POLICY -> "立即应用"
                    RoutingIssueAction.SWITCH_TO_RULE_MODE -> "切到规则"
                    RoutingIssueAction.OPEN_VPN_SCOPE -> "代理范围"
                    RoutingIssueAction.REPICK_TARGET -> "重新选择"
                    null -> null
                },
                onAction = issue.action?.let { act ->
                    {
                        when (act) {
                            RoutingIssueAction.RELOAD_POLICY -> graph.controller.reapplySettings()
                            RoutingIssueAction.SWITCH_TO_RULE_MODE -> graph.controller.setMode(ProxyMode.RULE)
                            RoutingIssueAction.OPEN_VPN_SCOPE -> controller.open(
                                SheetSpec("settings-perapp-from-app") { ctl ->
                                    PerAppSheet(graph, settings, state.phase == ConnPhase.CONNECTED, ctl)
                                },
                            )
                            RoutingIssueAction.REPICK_TARGET -> picking = true
                        }
                    }
                },
            )
        } else if (verification.awaitingNewConnections) {
            InsetDivider(16.dp)
            SheetRow(title = "新连接出口", value = "等待新连接")
        } else if (appliedGen != null && !verification.newExitSummary.isEmpty) {
            InsetDivider(16.dp)
            SheetRow(
                title = "新连接出口",
                value = verification.newExitSummary.label,
            )
        } else if (!verification.newExitSummary.isEmpty) {
            InsetDivider(16.dp)
            SheetRow(title = "当前出口", value = verification.newExitSummary.label)
        }
    }

    if (opError != null) {
        Text(
            opError!!,
            style = WispType.label,
            color = c.red,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
        )
    }

    // ---- Temporary App Policy (v1.3.0): 15m / 1h / this session, auto-reverts without mutating permanent rules
    if (supported && (liveRuleMode || activeTempRule != null)) {
        GroupTitle("临时策略", horizontal = 4.dp, top = 12.dp, bottom = 6.dp)
        SheetPanel {
            if (activeTempRule != null) {
                val rem = com.wisp.core.policy.TemporaryRules.formatRemaining(activeTempRule.expiresAtMs, nowMs)
                val targetLbl = com.wisp.core.policy.TemporaryRules.targetLabel(activeTempRule.target)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(
                        text = "临时$targetLbl",
                        tone = if (activeTempRule.target == Targets.DIRECT) StatusTone.NEUTRAL else StatusTone.ACCENT,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(rem, style = WispType.caption, color = c.mid, modifier = Modifier.weight(1f))
                    if (tempBusy) {
                        SmallSpinner(size = 16.dp)
                    } else {
                        RowAction("转为永久", onClick = {
                            tempBusy = true; opError = null
                            scope.launch {
                                val r = graph.controller.temporaryCoordinator?.convertToPermanent(activeTempRule.id)
                                tempBusy = false
                                if (r?.ok != true) opError = r?.message ?: "转永久失败"
                            }
                        })
                        Spacer(Modifier.width(12.dp))
                        RowAction("结束", color = c.red, onClick = {
                            tempBusy = true; opError = null
                            scope.launch {
                                val r = graph.controller.temporaryCoordinator?.revoke(activeTempRule.id)
                                tempBusy = false
                                if (r?.ok != true) opError = r?.message ?: "撤销失败"
                            }
                        })
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    WispSegment(
                        options = listOf("15 分钟", "1 小时", "本次连接"),
                        selectedIndex = tempDurationIdx,
                        onSelect = { tempDurationIdx = it },
                    )
                    Spacer(Modifier.height(10.dp))
                    val durationMs = when (tempDurationIdx) {
                        0 -> 15 * 60_000L
                        1 -> 60 * 60_000L
                        else -> null
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        com.wisp.app.ui.ChoiceChip(
                            text = "临时直连",
                            selected = false,
                            enabled = !tempBusy && !busy,
                            onClick = {
                                tempBusy = true; opError = null
                                scope.launch {
                                    val r = graph.controller.temporaryCoordinator?.createForApp(
                                        targetProfileId, packageName, Targets.DIRECT, durationMs, identity.label,
                                    )
                                    tempBusy = false
                                    if (r?.ok != true) opError = r?.message ?: "设置临时直连失败"
                                }
                            },
                        )
                        com.wisp.app.ui.ChoiceChip(
                            text = "临时代理",
                            selected = false,
                            enabled = !tempBusy && !busy,
                            onClick = {
                                tempBusy = true; opError = null
                                scope.launch {
                                    val r = graph.controller.temporaryCoordinator?.createForApp(
                                        targetProfileId, packageName, PolicyTargets.PROXY, durationMs, identity.label,
                                    )
                                    tempBusy = false
                                    if (r?.ok != true) opError = r?.message ?: "设置临时代理失败"
                                }
                            },
                        )
                        if (tempBusy) SmallSpinner(size = 16.dp)
                    }
                }
            }
        }
    }

    // One-tap close active/stale connections + promote-to-global + restore-to-default.
    val canPromote = configuredScope == PolicyScope.PROFILE &&
        configuredRaw != null && PolicyTargets.isGlobalAllowed(configuredRaw) && supported
    val canRestore = (configuredRaw != null || configuredScope == PolicyScope.PROFILE) && supported
    val activePreConns = remember(verification.preChangeConnections) { verification.preChangeConnections.filter { it.isActive } }
    val closeTargetConns = if (activePreConns.isNotEmpty()) activePreConns else activeAppConns
    val closeActionLabel = when {
        activePreConns.isNotEmpty() -> "断开旧连接 ${activePreConns.size}"
        activeAppConns.isNotEmpty() -> "断开连接 ${activeAppConns.size}"
        else -> null
    }
    if (canPromote || canRestore || closeActionLabel != null || (onOpenInspector != null && state.phase == ConnPhase.CONNECTED)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onOpenInspector != null && state.phase == ConnPhase.CONNECTED) {
                RowAction(
                    text = "专项观察",
                    enabled = !busy,
                    onClick = { onOpenInspector(packageName) },
                )
                Spacer(Modifier.width(14.dp))
            }
            if (closeActionLabel != null) {
                RowAction(
                    text = closeActionLabel,
                    color = c.red,
                    enabled = !busy,
                    onClick = {
                        graph.controller.closeConnections(closeTargetConns, identity.label)
                    },
                )
            }
            if (canPromote) {
                if (closeActionLabel != null) Spacer(Modifier.width(14.dp))
                RowAction(
                    text = "设为通用",
                    enabled = !busy,
                    onClick = {
                        busy = true
                        opError = null
                        scope.launch {
                            val res = graph.controller.policyCoordinator.promoteAppPolicyToGlobal(targetProfileId, packageName)
                            busy = false
                            if (!res.ok) opError = res.message ?: "升级失败"
                        }
                    },
                )
            }
            Spacer(Modifier.weight(1f))
            if (canRestore) {
                val restoreGlobal = configuredScope == PolicyScope.PROFILE && globalRaw != null
                RowAction(
                    text = if (restoreGlobal) "恢复通用策略" else "恢复跟随规则",
                    enabled = !busy,
                    onClick = {
                        if (restoreGlobal) applyTarget(globalRaw, PolicyScope.GLOBAL)
                        else applyTarget(null, PolicyScope.GLOBAL)
                    },
                )
            }
        }
    }

    // ---- Requests of this app (separated cleanly into post-change vs pre-change when edited in-session)
    val postConns = verification.postChangeConnections
    val preConns = verification.preChangeConnections
    val activeMode = if (state.phase == ConnPhase.CONNECTED) (state.activeMode ?: state.mode) else state.mode

    val primaryHeader = when {
        appliedGen != null && postConns.isNotEmpty() -> "新连接 ${postConns.size}"
        postConns.isNotEmpty() -> "请求明细 ${postConns.size}"
        else -> null
    }
    if (primaryHeader != null) {
        GroupTitle(primaryHeader, horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
        SheetPanel {
            postConns.take(40).forEachIndexed { i, conn ->
                if (i > 0) InsetDivider(16.dp)
                AppFlowItemRow(
                    conn = conn,
                    config = displayConfig,
                    appliedPolicy = state.appliedPolicy,
                    activeMode = activeMode,
                    labels = labels,
                    customRuleSetNames = customRuleSetNames,
                    onClick = { onOpenFlow(conn) },
                )
            }
        }
    }

    if (preConns.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        SheetPanel {
            SheetRow(
                title = "修改前连接",
                value = "${preConns.size} 条",
                trailing = {
                    Icon(
                        if (preChangeExpanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                        contentDescription = if (preChangeExpanded) "收起修改前连接" else "展开修改前连接",
                        tint = c.mid,
                        modifier = Modifier.size(16.dp),
                    )
                },
                onClick = { preChangeExpanded = !preChangeExpanded },
            )
            if (preChangeExpanded) {
                preConns.take(30).forEach { conn ->
                    InsetDivider(16.dp)
                    AppFlowItemRow(
                        conn = conn,
                        config = displayConfig,
                        appliedPolicy = state.appliedPolicy,
                        activeMode = activeMode,
                        labels = labels,
                        customRuleSetNames = customRuleSetNames,
                        muted = true,
                        onClick = { onOpenFlow(conn) },
                    )
                }
            }
        }
    }

    // ---- Expandable technical info & optional VPN-bypass escape hatch
    Spacer(Modifier.height(10.dp))
    SheetPanel {
        SheetRow(
            title = "应用信息",
            trailing = {
                Icon(
                    if (infoExpanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                    contentDescription = if (infoExpanded) "收起应用信息" else "展开应用信息",
                    tint = c.mid,
                    modifier = Modifier.size(16.dp),
                )
            },
            onClick = { infoExpanded = !infoExpanded },
        )
        if (infoExpanded) {
            var copiedPkg by remember { mutableStateOf(false) }
            LaunchedEffect(copiedPkg) {
                if (copiedPkg) {
                    delay(1_500)
                    copiedPkg = false
                }
            }
            InsetDivider(16.dp)
            SheetRow(
                title = "包名",
                value = if (copiedPkg) "已复制" else packageName,
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    if (runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("package", packageName)) }.isSuccess) {
                        copiedPkg = true
                    }
                },
            )
            InsetDivider(16.dp)
            SheetRow(
                title = "代理范围",
                value = if (verification.inVpnScope) "已接管" else "未接管",
            )
            val canExclude = supported && !busy && state.phase == ConnPhase.CONNECTED &&
                verification.inVpnScope &&
                configuredRaw == Targets.DIRECT &&
                packageName != context.packageName &&
                (settings.perAppMode != PerAppMode.ALLOW || settings.allowPackages.size > 1)
            if (canExclude) {
                InsetDivider(16.dp)
                SheetRow(
                    title = "从代理范围排除",
                    subtitle = "彻底绕过 VPN 与 Fake-IP，不再显示在连接列表",
                    titleColor = c.accent,
                    onClick = { confirmExclude = true },
                )
            }
        }
    }

    if (confirmExclude) {
        WispAlert(
            title = "从代理范围排除",
            message = "排除 ${identity.label} 后将完全绕过代理，对所有配置生效",
            confirmText = "确认排除",
            onConfirm = {
                confirmExclude = false
                busy = true
                scope.launch {
                    opError = graph.controller.excludeAppFromVpn(targetProfileId, packageName)
                    busy = false
                    if (opError == null) controller.closeIfTop("app-$packageName")
                }
            },
            onDismiss = { confirmExclude = false },
        )
    }
}

/** Detail sheet for non-single-app buckets (shared UID system services or unattributed flows). */
@Composable
internal fun BucketConnectionsSheet(
    graph: AppGraph,
    bucket: AppGroupSummary,
    controller: SheetController,
    onOpenFlow: (ConnectionUi) -> Unit,
) {
    val c = LocalWispColors.current
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val customRuleSetNames = remember(policyState.customRuleSets) {
        policyState.customRuleSets.associate { it.id to it.name }
    }
    val currentConfig by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val config = remember(currentConfig, state.runningProfileId, state.activeAttachedNodes) {
        currentConfig?.takeIf { it.id == state.runningProfileId }?.let {
            com.wisp.core.policy.AttachedNodeResolver.injectOutbounds(it, state.activeAttachedNodes)
        }
    }
    val allActive by graph.connections.allActive.collectAsStateWithLifecycle()
    val recentClosed by graph.connections.recentClosed.collectAsStateWithLifecycle()

    val conns = remember(allActive, recentClosed, bucket.kind) {
        (allActive + recentClosed).filter { conn ->
            val pkgs = conn.packageNames.filter { it.isNotBlank() }.distinct()
            when (bucket.kind) {
                AppBucketKind.SHARED -> pkgs.size > 1
                AppBucketKind.UNKNOWN -> pkgs.isEmpty()
                AppBucketKind.SINGLE_APP -> false
            }
        }
    }
    val activeMode = if (state.phase == ConnPhase.CONNECTED) (state.activeMode ?: state.mode) else state.mode

    SheetHeader(
        title = bucket.label,
        subtitle = when (bucket.kind) {
            AppBucketKind.SHARED -> "多个应用共用进程，不单独指定应用分流"
            else -> "无应用归属证据，不单独指定应用分流"
        },
        controller = controller,
    )
    if (conns.isEmpty()) {
        Text(
            "当前暂无连接",
            style = WispType.label,
            color = c.mid,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
        )
        return
    }
    SheetPanel {
        conns.take(50).forEachIndexed { i, conn ->
            if (i > 0) InsetDivider(16.dp)
            AppFlowItemRow(
                conn = conn,
                config = config,
                appliedPolicy = state.appliedPolicy,
                activeMode = activeMode,
                labels = emptyMap(),
                customRuleSetNames = customRuleSetNames,
                muted = conn.sessionGeneration < (state.rulesAppliedGen ?: 0),
                onClick = { onOpenFlow(conn) },
            )
        }
    }
}

@Composable
private fun AppFlowItemRow(
    conn: ConnectionUi,
    config: WispConfig?,
    appliedPolicy: com.wisp.core.policy.EffectivePolicy?,
    activeMode: ProxyMode?,
    labels: Map<String, String>,
    customRuleSetNames: Map<String, String> = emptyMap(),
    muted: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val exit = remember(config, conn) { recordedExit(config, conn) }
    val reason = remember(conn, config, appliedPolicy, activeMode, labels, customRuleSetNames, muted) {
        if (muted) previousRuleReason(conn) else translateRuleReason(conn, config, appliedPolicy, activeMode, labels, customRuleSetNames)
    }
    val totalBytes = conn.upload + conn.download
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
                color = if (muted || !conn.isActive) c.mid else c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                buildString {
                    append(reason.summary)
                    if (!conn.isActive) append(" · 已结束")
                },
                style = WispType.caption,
                color = if (muted) c.quiet else c.mid,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            StatusPill(
                text = exit.label,
                tone = exitTone,
                modifier = Modifier.widthIn(max = 120.dp),
            )
            if (totalBytes > 0L) {
                Spacer(Modifier.height(3.dp))
                Text(
                    formatBytes(totalBytes),
                    style = WispType.caption,
                    color = c.quiet,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(4.dp))
        Chevron()
    }
}
