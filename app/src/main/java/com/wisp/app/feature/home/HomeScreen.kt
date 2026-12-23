package com.wisp.app.feature.home

import com.wisp.app.ui.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.corebridge.CoreGroupItem
import com.wisp.app.data.ProfileSummary
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.service.formatBytes
import com.wisp.app.service.formatDuration
import com.wisp.app.service.label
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
    onOpenProfiles: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val speedResults by graph.speedTester.results.collectAsStateWithLifecycle()
    val connTotal by graph.connections.total.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val budget by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = com.wisp.app.data.AppSettings())
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.phase) {
        while (state.phase == ConnPhase.CONNECTED) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Wisp", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                state.phase.let {
                    when (it) {
                        ConnPhase.CONNECTED -> "已连接"
                        ConnPhase.CONNECTING -> "连接中…"
                        ConnPhase.DISCONNECTED -> "未连接"
                    }
                },
                style = MaterialTheme.typography.labelLarge,
                color = when (state.phase) {
                    ConnPhase.CONNECTED -> MaterialTheme.colorScheme.primary
                    ConnPhase.CONNECTING -> MaterialTheme.colorScheme.tertiary
                    ConnPhase.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }

        // Connect control
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (state.phase == ConnPhase.CONNECTED) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface,
            ),
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(
                    when (state.phase) {
                        ConnPhase.CONNECTED -> "已连接 · ${(state.activeMode ?: state.mode).label()}模式"
                        ConnPhase.CONNECTING -> "正在建立隧道…"
                        ConnPhase.DISCONNECTED -> if (config == null) "还没有可用配置" else "点击连接"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    when {
                        config == null -> "请先导入 Clash 订阅、分享链接或 Wisp JSON。"
                        state.phase == ConnPhase.CONNECTED -> "${state.runningProfileName ?: config.name} · ${state.groups.size} 个策略组"
                        else -> "连接前会检查配置、应用名单并请求 VPN 授权。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                if (config == null) {
                    Button(onClick = onOpenProfiles, modifier = Modifier.fillMaxWidth()) {
                        Text("去导入配置")
                    }
                } else {
                    Button(
                        onClick = { graph.controller.toggleConnection() },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = if (state.phase == ConnPhase.CONNECTED) ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ) else ButtonDefaults.buttonColors(),
                    ) {
                        Icon(
                            if (state.phase == ConnPhase.CONNECTED) Icons.Filled.Warning else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(
                            when (state.phase) {
                                ConnPhase.CONNECTED -> "断开"
                                ConnPhase.CONNECTING -> "取消连接"
                                ConnPhase.DISCONNECTED -> "连接"
                            },
                        )
                    }
                }
            }
        }

        // Mode selection (FR-05)
        SectionCard("模式") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(ProxyMode.RULE, ProxyMode.GLOBAL, ProxyMode.DIRECT).forEach { m ->
                    FilterChip(
                        selected = state.mode == m,
                        onClick = { graph.controller.setMode(m) },
                        label = { Text((m.label()) + "模式") },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                when (state.mode) {
                    ProxyMode.RULE -> "按配置规则顺序匹配，未命中走兜底 MATCH；范围内应用流量走规则与默认代理。"
                    ProxyMode.GLOBAL -> "忽略业务分流规则，范围内应用全部走默认代理；默认代理永远指向代理节点。"
                    ProxyMode.DIRECT -> "停止内核并关闭 VPN，不接管任何流量。再次连接会恢复上次的规则或全局模式。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.mode == ProxyMode.DIRECT) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "切回规则/全局后${if (budget.autoReconnect) "会自动重连（可在设置中关闭）" else "不会自动重连（设置已关闭切模式自动重连）"}。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        budget.startNotice?.let { notice ->
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    androidx.compose.material3.TextButton(onClick = {
                        scope.launch { graph.settingsStore.setStartNotice(null) }
                    }) { Text("知道了") }
                }
            }
        }

        // Error card
        state.error?.let { err ->
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(err.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
                    Spacer(Modifier.height(4.dp))
                    Text(err.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        buildString {
                            if (err.code.isNotBlank()) append("错误码 ${err.code}")
                            if (!err.detail.isNullOrBlank()) {
                                if (isNotEmpty()) append(" · ")
                                append(err.detail)
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f),
                    )
                }
            }
        }

        // Status card (FR-10)
        if (config != null) {
            val groups: List<CoreGroup> = state.groups
            val outbounds: List<CoreGroupItem> = state.outbounds
            val actualId = remember(config, groups) { resolveActualNodeId(config, groups) }
            val defaultName = remember(config) {
                val g = config.groups.firstOrNull { it.id == config.defaultProxy }
                g?.name ?: kernelTargetName(config, config.defaultProxy)
            }
            val actualName = when {
                state.phase != ConnPhase.CONNECTED -> "连接后显示"
                actualId == null -> "未知"
                else -> kernelTargetName(config, actualId)
            }
            val delayMs = if (state.phase == ConnPhase.CONNECTED) delayForNode(actualId, outbounds, groups, speedResults[actualId]) else null
            val speed = state.status?.let { s ->
                if (s.trafficAvailable) "↑ ${formatBytes(s.uplink)}/s  ↓ ${formatBytes(s.downlink)}/s" else null
            }
            val elapsed = state.startedAtMs?.takeIf { state.phase == ConnPhase.CONNECTED }?.let { (now - it).coerceAtLeast(0) }

            SectionCard("当前状态") {
                InfoRow("配置", state.runningProfileName ?: config.name)
                InfoRow("模式", (state.activeMode ?: state.mode).label())
                InfoRow("默认代理", defaultName)
                InfoRow("实际节点", actualName)
                InfoRow("最近延迟", when {
                    state.phase != ConnPhase.CONNECTED -> "—"
                    delayMs != null -> "$delayMs ms"
                    speedResults[actualId] == com.wisp.app.data.SpeedState.Failed -> "失败"
                    speedResults[actualId] == com.wisp.app.data.SpeedState.Testing -> "测速中…"
                    else -> "未测"
                })
                InfoRow("上行速率", if (state.phase == ConnPhase.CONNECTED) speed?.substringBefore("  ")?.removePrefix("↑ ") ?: "—" else "—")
                InfoRow("下行速率", if (state.phase == ConnPhase.CONNECTED) speed?.substringAfter("↓ ") ?: "—" else "—")
                InfoRow("活动连接", if (state.phase == ConnPhase.CONNECTED) "$connTotal 条" else "—")
                InfoRow("运行时长", elapsed?.let { formatDuration(it) } ?: "—")
                Spacer(Modifier.height(4.dp))
                Text(
                    "“已连接”表示隧道与内核已就绪；默认代理不等于所有流量的实际出口，实际走向以规则、策略组和活动连接为准。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (state.runtimeWarnings.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("运行期提示（${state.runtimeWarnings.size}）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        state.runtimeWarnings.take(6).forEach { w ->
                            Text("${w.code} ${w.message}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = onOpenProfiles, modifier = Modifier.weight(1f)) { Text("管理配置") }
                OutlinedButton(onClick = onOpenSettings, modifier = Modifier.weight(1f)) { Text("设置") }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
