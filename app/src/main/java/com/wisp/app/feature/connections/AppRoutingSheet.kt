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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppIdentity
import com.wisp.app.data.AppSettings
import com.wisp.app.feature.proxy.policyTargetOptions
import com.wisp.app.feature.settings.PerAppSheet
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.CloseButton
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IssueRow
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispType
import com.wisp.app.ui.pressFeedback
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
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
                .border(1.dp, c.edge, shape),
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
 * Per-app detail, in-place routing override and post-change verification sheet (PRD §3.9, CONTRACT §14).
 * Stays open across soft reloads so the user can immediately observe new connections' actual exits.
 */
@Composable
internal fun AppRoutingSheet(
    graph: AppGraph,
    packageName: String,
    controller: SheetController,
    onOpenFlow: (ConnectionUi) -> Unit,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val state by graph.controller.state.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val currentConfig by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val allActive by graph.connections.allActive.collectAsStateWithLifecycle()
    val recentClosed by graph.connections.recentClosed.collectAsStateWithLifecycle()

    val targetProfileId = state.runningProfileId ?: index.currentId
    val config: WispConfig? = currentConfig?.takeIf { it.id == targetProfileId } ?: currentConfig
    val scheme = state.appliedPolicy?.scheme
        ?: index.profiles.firstOrNull { it.id == targetProfileId }?.scheme
    val policy: ProfilePolicy = targetProfileId?.let { policyState.profiles[it] } ?: ProfilePolicy()
    val configuredRaw = policy.appPolicies[packageName]
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    var identity by remember(packageName) {
        mutableStateOf(graph.appLabels.cachedIdentities(listOf(packageName))[packageName] ?: AppIdentity(packageName, packageName, null))
    }
    LaunchedEffect(packageName) {
        identity = graph.appLabels.resolveIdentities(listOf(packageName))[packageName]
            ?: AppIdentity(packageName, packageName, null)
    }

    val appConns = remember(allActive, recentClosed, packageName) {
        (allActive + recentClosed).filter { singleAppPackage(it) == packageName }
    }
    val appliedGen = state.appPolicyAppliedGen[packageName]
    val labels = remember(identity) { mapOf(packageName to identity.label) }
    val verification = remember(
        packageName, config, configuredRaw, scheme, targetProfileId, state, appConns, appliedGen, supported, labels,
    ) {
        verifyAppRouting(
            packageName = packageName,
            config = config,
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
            kernelGroups = state.groups,
            labels = labels,
        )
    }

    var picking by rememberSaveable(packageName) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var opError by remember { mutableStateOf<String?>(null) }
    var preChangeExpanded by rememberSaveable(packageName) { mutableStateOf(false) }
    var infoExpanded by rememberSaveable(packageName) { mutableStateOf(false) }
    var confirmExclude by remember { mutableStateOf(false) }

    val options = remember(config, configuredRaw) {
        val raw = policyTargetOptions(config, includeFollow = true, includeReject = false)
        // Avoid redundant single-node / default-group entries when there is only one proxy candidate.
        if (config != null && config.nodes.size <= 1 && config.groups.size <= 1) {
            raw.filter {
                it.raw == APP_FOLLOW || it.raw == Targets.DIRECT || it.raw == PolicyTargets.PROXY || it.raw == configuredRaw
            }
        } else raw
    }
    val smartDirect = remember(scheme, packageName) {
        Scheme.normalize(scheme) == Scheme.SMART && packageName in PolicyEngine.smartDirectApps
    }

    fun applyTarget(raw: String?) {
        val pid = targetProfileId ?: return
        if (busy) return
        busy = true
        opError = null
        scope.launch {
            val res = graph.controller.appPolicyCoordinator.setAppPolicy(pid, packageName, raw)
            busy = false
            if (res.ok) {
                picking = false
            } else {
                opError = res.message ?: "修改失败"
            }
        }
    }

    // Header: crisp app icon + name + close button (package name lives in expandable app info).
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 2.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBadge(icon = identity.icon, size = 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                identity.label,
                style = WispType.sheetTitle,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (verification.postChangeConnections.isNotEmpty() || verification.awaitingNewConnections) {
                Spacer(Modifier.height(2.dp))
                val activeCnt = verification.postChangeConnections.count { it.isActive }
                val sub = when {
                    verification.awaitingNewConnections -> "已应用 · 等待新连接"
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
        val canEdit = supported && targetProfileId != null && !busy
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
                        modifier = Modifier.size(18.dp),
                    )
                }
            },
            onClick = if (canEdit) ({ picking = !picking; opError = null }) else null,
        )

        if (picking && canEdit) {
            val currentChoice = configuredRaw ?: APP_FOLLOW
            options.forEach { option ->
                RowDivider(Modifier.padding(horizontal = 20.dp))
                val sub = when {
                    option.raw == APP_FOLLOW && smartDirect -> "智能分流 · 直连"
                    option.raw == APP_FOLLOW -> null
                    else -> option.sub
                }
                SheetRow(
                    title = option.label,
                    subtitle = sub,
                    checked = currentChoice == option.raw,
                    onClick = {
                        val next = option.raw.takeUnless { it == APP_FOLLOW }
                        if (next == configuredRaw) picking = false else applyTarget(next)
                    },
                )
            }
        }

        // Verification readouts: distinguish configured vs effective vs new-connection exit only as needed.
        if (verification.hasAnomaly) {
            if (verification.effectiveLabel != verification.configuredLabel) {
                RowDivider(Modifier.padding(horizontal = 20.dp))
                SheetRow(title = "实际生效", value = verification.effectiveLabel)
            }
            if (!verification.newExitSummary.isEmpty) {
                RowDivider(Modifier.padding(horizontal = 20.dp))
                SheetRow(
                    title = if (appliedGen != null) "新连接出口" else "当前出口",
                    value = verification.newExitSummary.label,
                )
            }
            val issue = verification.issue!!
            RowDivider(Modifier.padding(horizontal = 20.dp))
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
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(title = "新连接出口", value = "等待新连接")
        } else if (appliedGen != null && !verification.newExitSummary.isEmpty) {
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = "新连接出口",
                value = verification.newExitSummary.label,
                titleColor = c.ink,
            )
        } else if (!verification.newExitSummary.isEmpty) {
            RowDivider(Modifier.padding(horizontal = 20.dp))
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

    // One-tap restore to default when customized.
    if (configuredRaw != null && supported && targetProfileId != null) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            RowAction(
                text = "恢复跟随规则",
                enabled = !busy,
                onClick = { applyTarget(null) },
            )
        }
    }

    // ---- Requests of this app (separated cleanly into post-change vs pre-change when edited in-session)
    val postConns = verification.postChangeConnections
    val preConns = verification.preChangeConnections
    val activeMode = if (state.phase == ConnPhase.CONNECTED) (state.activeMode ?: state.mode) else state.mode

    val primaryHeader = when {
        appliedGen != null && postConns.isNotEmpty() -> "新连接 · ${postConns.size}"
        appliedGen != null -> "新连接"
        postConns.isNotEmpty() -> "请求明细 · ${postConns.size}"
        else -> null
    }
    if (primaryHeader != null) {
        GroupTitle(primaryHeader, horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
        if (postConns.isEmpty()) {
            Text(
                "返回应用发起新请求后，此处将显示实际命中与出口。",
                style = WispType.label,
                color = c.mid,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            )
        } else {
            SheetPanel {
                postConns.take(40).forEachIndexed { i, conn ->
                    if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                    AppFlowItemRow(
                        conn = conn,
                        config = config,
                        appliedPolicy = state.appliedPolicy,
                        activeMode = activeMode,
                        labels = labels,
                        onClick = { onOpenFlow(conn) },
                    )
                }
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
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = { preChangeExpanded = !preChangeExpanded },
            )
            if (preChangeExpanded) {
                preConns.take(30).forEach { conn ->
                    RowDivider(Modifier.padding(horizontal = 20.dp))
                    AppFlowItemRow(
                        conn = conn,
                        config = config,
                        appliedPolicy = state.appliedPolicy,
                        activeMode = activeMode,
                        labels = labels,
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
                    modifier = Modifier.size(18.dp),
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
            RowDivider(Modifier.padding(horizontal = 20.dp))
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
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = "代理范围",
                value = if (verification.inVpnScope) "已接管" else "未接管（始终直连）",
            )
            val canExclude = supported &&
                verification.inVpnScope &&
                configuredRaw == Targets.DIRECT &&
                packageName != context.packageName &&
                (settings.perAppMode != PerAppMode.ALLOW || settings.allowPackages.size > 1)
            if (canExclude) {
                RowDivider(Modifier.padding(horizontal = 20.dp))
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
            message = "排除「${identity.label}」后，其流量与 DNS 将完全绕过 Wisp，对所有配置生效，且不会再出现在连接列表中。",
            confirmText = "确认排除",
            onConfirm = {
                confirmExclude = false
                scope.launch {
                    val ok = graph.controller.excludeAppFromVpn(packageName)
                    if (ok) controller.close() else opError = "无法排除：仅代理模式至少需保留一个应用"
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
    val currentConfig by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val config = currentConfig?.takeIf { it.id == state.runningProfileId } ?: currentConfig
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
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            AppFlowItemRow(
                conn = conn,
                config = config,
                appliedPolicy = state.appliedPolicy,
                activeMode = activeMode,
                labels = emptyMap(),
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
    muted: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val exit = remember(config, conn) { recordedExit(config, conn) }
    val reason = remember(conn, config, appliedPolicy, activeMode, labels) {
        translateRuleReason(conn, config, appliedPolicy, activeMode, labels)
    }
    val totalBytes = conn.upload + conn.download
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WispRowMinHeight)
            .pressFeedback(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 11.dp),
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
            Spacer(Modifier.height(3.dp))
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
            Text(
                exit.label,
                style = WispType.value,
                color = when {
                    muted -> c.mid
                    exit.kind == 0 -> c.warn
                    exit.kind == 3 -> c.red
                    !conn.isActive -> c.mid
                    else -> c.ink
                },
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 120.dp),
            )
            if (totalBytes > 0L) {
                Spacer(Modifier.height(2.dp))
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
