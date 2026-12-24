package com.wisp.app.feature.home

import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.activeResourceWarnings
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.SpeedState
import com.wisp.app.feature.proxy.PolicyDirtyPanel
import com.wisp.app.ui.formatTrafficAmount
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.service.UpdateUi
import com.wisp.app.ui.ActivityCard
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LatencySlot
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PowerToggle
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SchemeSheet
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispType
import com.wisp.app.ui.relativeTime
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(
    graph: AppGraph,
    state: RunState,
    config: WispConfig?,
    summary: ProfileSummary?,
    settings: AppSettings,
    sheets: SheetController,
    onOpenProfiles: () -> Unit,
    onOpenConnections: () -> Unit,
    onOpenProxy: (showGroups: Boolean) -> Unit,
    onPickDefault: () -> Unit,
    onImport: (HomeImport) -> Unit,
) {
    val c = LocalWispColors.current
    val speed by graph.speedTester.results.collectAsStateWithLifecycle()
    val traffic by graph.controller.traffic.collectAsStateWithLifecycle()
    val connTotal by graph.connections.total.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.phase) {
        while (state.phase != ConnPhase.DISCONNECTED) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }

    val direct = state.mode == ProxyMode.DIRECT
    val live = state.phase == ConnPhase.CONNECTED
    val busy = state.phase == ConnPhase.CONNECTING
    val status = when {
        direct && state.phase == ConnPhase.DISCONNECTED -> "直连"
        busy -> "连接中"
        live -> "已连接"
        else -> "未连接"
    }
    val checked = !(direct && state.phase == ConnPhase.DISCONNECTED) && (live || busy)

    WispPage(
        title = "Wisp",
        backgroundTint = true,
        actions = {
            PowerToggle(
                status = status,
                checked = checked,
                onClick = {
                    if (config == null) onImport(HomeImport.ADD)
                    else graph.controller.toggleConnection()
                },
            )
        },
    ) {
        if (config == null) {
            GroupTitle("导入配置", Modifier.padding(start = 0.dp, top = 4.dp))
            Panel(padding = PaddingValues(0.dp)) {
                ImportOptions(onPick = onImport)
            }
            return@WispPage
        }

        val view = remember(config, state.groups, settings.savedSelections) {
            DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
        }
        val nodeId = view.selectedNodeId

        // ---- session activity: one quiet row when disconnected, full card when connected
        if (!live) {
            Panel(padding = PaddingValues(0.dp)) {
                HomeRow(title = "网络活动", onClick = onOpenConnections) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${connTotal} 个连接", style = WispType.value, color = c.mid)
                        Spacer(Modifier.width(6.dp))
                        Chevron()
                    }
                }
            }
        } else {
            val latencyState = nodeId?.let { speed[it] }
            ActivityCard(
                traffic = traffic,
                elapsedMs = state.startedAtMs?.let { (now - it).coerceAtLeast(0) } ?: 0L,
                connections = connTotal,
                latency = latencyState,
                showStrip = true,
                onOpenConnections = onOpenConnections,
                onTestLatency = nodeId?.let { id -> { graph.controller.testNodes(listOf(id)) } },
                live = live,
            )
        }

        if (live && (state.policyDirty || state.nodeDirty)) {
            Spacer(Modifier.height(16.dp))
            PolicyDirtyPanel(graph)
        }
        state.error?.let { err ->
            Spacer(Modifier.height(12.dp))
            ErrorPanel(
                title = err.title,
                hint = err.hint,
                detail = buildString {
                    if (err.code.isNotBlank()) append("错误码 ${err.code}")
                    if (!err.detail.isNullOrBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(err.detail)
                    }
                },
                dismiss = { graph.controller.dismissError() },
            )
        }

        Spacer(Modifier.height(16.dp))
        Panel(padding = PaddingValues(0.dp)) {
            Column(Modifier.padding(horizontal = 20.dp).padding(top = 14.dp)) {
                WispSegment(
                    options = listOf("规则", "全局", "直连"),
                    selectedIndex = when (state.mode) {
                        ProxyMode.RULE -> 0
                        ProxyMode.GLOBAL -> 1
                        ProxyMode.DIRECT -> 2
                    },
                    onSelect = { index ->
                        graph.controller.setMode(
                            when (index) {
                                0 -> ProxyMode.RULE
                                1 -> ProxyMode.GLOBAL
                                else -> ProxyMode.DIRECT
                            },
                        )
                    },
                )
                Spacer(Modifier.height(4.dp))
            }
            if (state.recovery.showInline) {
                HomeRow(
                    title = "网络恢复",
                    trailingValue = state.recovery.statusText ?: "正在恢复…",
                    onClick = { graph.controller.recoverNow() },
                )
                RowDivider(Modifier.padding(horizontal = 20.dp))
            }
            if (state.mode == ProxyMode.RULE) {
                val scheme = Scheme.normalize(summary?.scheme)
                val appliedScheme = if (live) Scheme.normalize(state.appliedPolicy?.scheme ?: scheme) else scheme
                val hasAutoOverride = live && state.recovery.appliedOverrideScheme != null
                HomeRow(
                    title = "分流",
                    trailingValue = Scheme.label(appliedScheme) + if (hasAutoOverride) " · 自动" else "",
                    onClick = {
                        sheets.open(SheetSpec("home-scheme") { ctl ->
                            SchemeSheet(
                                current = appliedScheme,
                                reload = live && state.activeMode == ProxyMode.RULE,
                                onSelect = { chosen ->
                                    ctl.close()
                                    graph.controller.setScheme(config.id, chosen)
                                },
                                controller = ctl,
                            )
                        })
                    },
                )
                RowDivider(Modifier.padding(horizontal = 20.dp))
            }
            HomeRow(
                title = "默认代理",
                trailingValue = view.label,
                onClick = {
                    if (view.canQuickPick || view.singleNodeId != null) onPickDefault() else onOpenProxy(view.complex)
                },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            ConfigRow(
                summary = summary,
                config = config,
                update = summary?.let { state.updates[it.id] },
                onOpenProfiles = onOpenProfiles,
                onRefresh = { summary?.let { graph.controller.updateProfileFromUi(it.id) } },
                onRetryResources = { summary?.let { graph.controller.retryResourcesFromUi(it.id) } },
            )
        }
    }
}

enum class HomeImport { ADD, SCAN, PHOTO, URL, PASTE, FILE }

@Composable
fun ImportOptions(onPick: (HomeImport) -> Unit) {
    val c = LocalWispColors.current
    val items = listOf(
        "扫描二维码" to HomeImport.SCAN,
        "从图片识别二维码" to HomeImport.PHOTO,
        "订阅地址" to HomeImport.URL,
        "从剪贴板导入" to HomeImport.PASTE,
        "选择文件" to HomeImport.FILE,
    )
    Column(Modifier.fillMaxWidth()) {
        items.forEachIndexed { i, (label, kind) ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            Pressable(
                onClick = { onPick(kind) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 57.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 57.dp).padding(horizontal = 20.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, style = WispType.bodyStrong.copy(color = c.accent), modifier = Modifier.weight(1f))
                    Chevron()
                }
            }
        }
    }
}

/** Standard 57dp row: title left, trailing value or custom content, optional chevron. */
@Composable
private fun HomeRow(
    title: String,
    onClick: (() -> Unit)? = null,
    trailingValue: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val interaction = remember { MutableInteractionSource() }
    val base = Modifier.fillMaxWidth().heightIn(min = 57.dp)
    val rowModifier = if (onClick != null) {
        base.clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
    } else base
    Row(
        modifier = rowModifier.padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = WispType.bodyStrong, color = c.ink)
        Spacer(Modifier.width(12.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            if (trailing != null) trailing()
            else if (trailingValue != null) {
                Text(
                    trailingValue,
                    style = WispType.value,
                    color = c.mid,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (onClick != null) {
                    Spacer(Modifier.width(6.dp))
                    Chevron()
                }
            }
        }
    }
}

/**
 * Current config row merged with subscription status (PRD §3.5 A): name plus one compact
 * second line ("12 分钟前 · 剩余 12.5 GB") and a single refresh icon for subscriptions.
 */
@Composable
private fun ConfigRow(
    summary: ProfileSummary?,
    config: WispConfig,
    update: UpdateUi?,
    onOpenProfiles: () -> Unit,
    onRefresh: () -> Unit,
    onRetryResources: () -> Unit,
) {
    val c = LocalWispColors.current
    val isSubscription = !summary?.sourceUrl.isNullOrBlank()
    val interaction = remember { MutableInteractionSource() }
    val busy = update?.busy == true
    val failed = update?.ok == false
    val pending = summary?.pendingUpdate != null
    val hasResourceIssue = summary != null && summary.activeResourceWarnings().isNotEmpty()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 57.dp)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onOpenProfiles)
            .padding(start = 20.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                summary?.name ?: config.name,
                style = WispType.bodyStrong,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            val (line, color) = when {
                failed -> (update?.failureText ?: "更新失败，已保留当前配置") to c.warn
                busy -> "正在更新…" to c.mid
                pending -> "后台更新待应用" to c.accent
                hasResourceIssue -> "部分资源需要处理" to c.warn
                else -> configSubline(summary, isSubscription) to c.mid
            }
            Text(line, style = WispType.caption, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            isSubscription && busy -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                SmallSpinner(color = c.accent, size = 18.dp)
            }
            isSubscription && failed -> IconTool(WispIcons.Refresh, "重试更新", onRefresh)
            isSubscription -> IconTool(WispIcons.Refresh, "更新订阅", onRefresh)
            hasResourceIssue -> IconTool(WispIcons.Refresh, "重试资源", onRetryResources)
            else -> Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { Chevron() }
        }
    }
}

private fun configSubline(summary: ProfileSummary?, isSubscription: Boolean): String {
    if (summary == null) return ""
    val parts = mutableListOf<String>()
    val userinfo = summary.userinfo
    if (isSubscription && userinfo != null) {
        if (userinfo.hasExpire && userinfo.expireEpochSec!! <= System.currentTimeMillis() / 1000L) {
            parts += "订阅已到期"
        } else if (userinfo.hasQuota && userinfo.exhausted) {
            parts += "流量已用尽"
        } else if (userinfo.hasQuota) {
            userinfo.remainingBytes?.let { parts += "剩余 ${formatTrafficAmount(it)}" }
        }
    }
    val whenText = relativeTime(summary.lastSuccessAt ?: summary.updatedAt)
    if (parts.isEmpty()) return if (isSubscription) "更新于 $whenText" else "本地配置 · $whenText"
    return "$whenText · ${parts.joinToString(" · ")}"
}

@Composable
private fun ErrorPanel(title: String, hint: String, detail: String, dismiss: () -> Unit) {
    val c = LocalWispColors.current
    Panel(padding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = WispType.bodyStrong, color = c.warn, modifier = Modifier.weight(1f))
                com.wisp.app.ui.RowAction("知道了", dismiss)
            }
            Text(hint, style = WispType.label, color = c.mid, lineHeight = 22.sp)
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(detail, style = WispType.caption, color = c.mid)
            }
        }
    }
}
