package com.wisp.app.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.SpeedState
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.ui.ActivityCard
import com.wisp.app.ui.expireLabel
import com.wisp.app.ui.formatTrafficAmount
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PowerToggle
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispType
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.latencyFor
import com.wisp.app.ui.relativeTime
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    graph: AppGraph,
    state: RunState,
    config: WispConfig?,
    summary: ProfileSummary?,
    settings: AppSettings,
    onOpenProfiles: () -> Unit,
    onOpenConnections: () -> Unit,
    onOpenProxy: () -> Unit,
    onOpenSettings: () -> Unit,
    onPickDefault: () -> Unit,
    onImport: (HomeImport) -> Unit,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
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
        direct && state.phase == ConnPhase.DISCONNECTED -> "直连 · VPN 已关"
        busy -> "连接中"
        live -> "已连接"
        else -> "未连接"
    }
    val checked = if (direct && state.phase == ConnPhase.DISCONNECTED) false else live || busy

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
            GroupTitle("添加配置", Modifier.padding(start = 0.dp, top = 4.dp))
            Panel(padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                ImportOptions(onPick = onImport)
            }
            return@WispPage
        }

        // ---- network activity (one line when not connected; full card when connected)
        if (!live) {
            Panel(padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                HomeRow(title = "网络活动", onClick = onOpenConnections) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("0 个连接", style = WispType.value, color = c.mid)
                        Spacer(Modifier.padding(start = 8.dp))
                        Chevron()
                    }
                }
            }
        } else {
            val view = remember(config, state.groups, settings.savedSelections) {
                DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
            }
            val nodeId = view.selectedNodeId
            val manual = nodeId?.let { speed[it] }
            val delay = latencyFor(state, speed, nodeId)
            val testing = manual is SpeedState.Testing
            ActivityCard(
                traffic = traffic,
                elapsedMs = state.startedAtMs?.let { (now - it).coerceAtLeast(0) } ?: 0L,
                connections = connTotal,
                delayMs = delay,
                testing = testing,
                showStrip = true,
                onOpenConnections = onOpenConnections,
                onTestLatency = {
                    if (nodeId != null) graph.controller.testNodes(listOf(nodeId))
                },
            )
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
        val view = remember(config, state.groups, settings.savedSelections) {
            DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
        }
        val nodeId = view.selectedNodeId
        val delay = latencyFor(state, speed, nodeId)
        val testing = speed[nodeId] is SpeedState.Testing

        Panel(padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Column(Modifier.padding(horizontal = 20.dp).padding(top = 16.dp)) {
                WispSegment(
                    options = listOf("规则", "全局", "直连"),
                    selectedIndex = when (state.mode) {
                        ProxyMode.RULE -> 0
                        ProxyMode.GLOBAL -> 1
                        ProxyMode.DIRECT -> 2
                    },
                    onSelect = { index ->
                        val target = when (index) {
                            0 -> ProxyMode.RULE
                            1 -> ProxyMode.GLOBAL
                            else -> ProxyMode.DIRECT
                        }
                        graph.controller.setMode(target)
                    },
                )
                Spacer(Modifier.height(5.dp))
            }
            // Default proxy: single direct node tests latency in place; multi-member opens the sheet.
            val singleTestable = view.singleNodeId != null
            HomeRow(
                title = "默认代理",
                trailingValue = view.label,
                onClick = {
                    when {
                        singleTestable -> if (live && nodeId != null && !testing) graph.controller.testNodes(listOf(nodeId))
                        view.canQuickPick -> onPickDefault()
                        else -> onOpenProxy()
                    }
                },
            ) {
                if (singleTestable && live) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        when {
                            testing -> Text("测速中", style = WispType.value, color = c.mid)
                            delay != null && delay > 0 -> Text("$delay ms", style = WispType.value.copy(color = c.accent, fontWeight = FontWeight.Medium))
                            speed[nodeId] == SpeedState.Failed -> Text("失败", style = WispType.value, color = c.warn)
                            else -> Text("测速", style = WispType.value.copy(color = c.accent, fontWeight = FontWeight.Medium))
                        }
                    }
                } else {
                    Text(view.label, style = WispType.value, color = c.mid, maxLines = 1)
                    Spacer(Modifier.padding(start = 8.dp))
                    Chevron()
                }
            }
            RowDivider(Modifier.padding(horizontal = 20.dp))
            HomeRow(title = "当前配置", trailingValue = summary?.name ?: config.name, onClick = onOpenProfiles) {
                Text(summary?.name ?: config.name, style = WispType.value, color = c.mid, maxLines = 1)
                Spacer(Modifier.padding(start = 8.dp))
                Chevron()
            }
        }

        Spacer(Modifier.height(16.dp))
        SubscriptionPanel(
            graph = graph,
            summary = summary,
            state = state,
            onOpenProfiles = onOpenProfiles,
            onOpenProxy = onOpenProxy,
            onOpenSettings = onOpenSettings,
        )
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

/** Standard 57dp home row: title left, trailing value, optional chevron handled by caller. */
@Composable
private fun HomeRow(
    title: String,
    onClick: (() -> Unit)? = null,
    trailingValue: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val base = Modifier.fillMaxWidth().heightIn(min = 57.dp)
    val rowModifier = if (onClick != null) {
        base.then(
            Modifier.clickableNoRipple(onClick),
        )
    } else base
    Row(
        modifier = rowModifier.padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = WispType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
        if (trailing != null) trailing()
        else if (trailingValue != null) {
            Text(trailingValue, style = WispType.value, color = c.mid, maxLines = 1)
            Spacer(Modifier.padding(start = 8.dp))
            Chevron()
        }
    }
}

@Composable
private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    return this.then(
        Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            role = androidx.compose.ui.semantics.Role.Button,
            onClick = onClick,
        ),
    )
}

@Composable
private fun ErrorPanel(title: String, hint: String, detail: String, dismiss: () -> Unit) {
    val c = LocalWispColors.current
    Panel(padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = WispType.bodyStrong, color = c.warn, modifier = Modifier.weight(1f))
                RowAction("知道了", dismiss)
            }
            Text(hint, style = WispType.label, color = c.mid, lineHeight = 22.sp)
            if (detail.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(detail, style = WispType.caption, color = c.mid)
            }
        }
    }
}

@Composable
private fun SubscriptionPanel(
    graph: AppGraph,
    summary: ProfileSummary?,
    state: RunState,
    onOpenProfiles: () -> Unit,
    onOpenProxy: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val c = LocalWispColors.current
    val isSubscription = summary != null && !summary.sourceUrl.isNullOrBlank()
    val update = state.update?.takeIf { it.profileId == summary?.id }
    val scope = rememberCoroutineScope()
    Panel(padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(if (isSubscription) "订阅" else "本地配置", style = WispType.caption, color = c.mid)
                Spacer(Modifier.height(3.dp))
                val sub = summary
                val headline = when {
                    update?.busy == true -> "正在更新…"
                    update?.ok == false -> "更新失败"
                    summary == null -> "—"
                    summary.sourceUrl.isNullOrBlank() -> "上次更新 ${relativeTime(summary.updatedAt)}"
                    else -> quotaLineOrSummary(summary)
                }
                Text(
                    headline,
                    style = WispType.body.copy(fontWeight = FontWeight.SemiBold),
                    color = if (update?.ok == false) c.warn else c.ink,
                )
            }
            if (isSubscription && summary != null) {
                val busy = update?.busy == true
                val label = when {
                    busy -> "更新中…"
                    update?.ok == true -> "已更新"
                    update?.ok == false -> "重试"
                    else -> "更新"
                }
                RowAction(
                    text = label,
                    onClick = {
                        scope.launch { graph.controller.updateProfileFromUi(summary.id) }
                    },
                    enabled = !busy,
                    busy = false,
                )
            }
        }
        val err = update?.error
        if (update?.ok == false && err != null && summary != null) {
            RowDivider(Modifier.padding(horizontal = 20.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(err.title, style = WispType.label, color = c.warn)
                    Text("已保留原配置", style = WispType.caption, color = c.mid)
                }
                RowAction("重试", {
                    scope.launch { graph.controller.updateProfileFromUi(summary.id) }
                })
            }
        }
    }
}

/**
 * Home subscription summary line (PRD §3.3 C, docs/preview views.js home):
 * quota/remaining only when the server sent a valid `Subscription-Userinfo`; otherwise just the
 * last successful time. Expired and exhausted states are shown explicitly; nothing is invented.
 */
@Composable
private fun quotaLineOrSummary(summary: ProfileSummary): String {
    val userinfo = summary.userinfo
    if (userinfo != null) {
        if (userinfo.hasQuota) {
            if (userinfo.exhausted) return "流量已用尽"
            val remaining = userinfo.remainingBytes
            if (remaining != null) return "剩余 ${formatTrafficAmount(remaining)}"
        }
        if (userinfo.hasExpire) {
            val expired = expireLabel(userinfo.expireEpochSec!!)
            if (expired.startsWith("已于")) return "订阅已到期"
        }
    }
    return "上次更新 ${relativeTime(summary.lastSuccessAt ?: summary.updatedAt)}"
}
