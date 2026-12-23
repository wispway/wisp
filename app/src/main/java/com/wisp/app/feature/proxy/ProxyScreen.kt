package com.wisp.app.feature.proxy

import com.wisp.app.ui.*

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.SpeedState
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.service.label
import com.wisp.core.model.GroupType
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig

@Composable
fun ProxyScreen(graph: AppGraph, config: WispConfig?, state: RunState) {
    if (config == null) {
        Column(Modifier.fillMaxSize().padding(24.dp)) {
            Text("还没有可用配置", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text("请先在“配置”页导入订阅、分享链接或本地文件。", style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    var subTab by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = subTab) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 }, text = { Text("节点") })
            Tab(selected = subTab == 1, onClick = { subTab = 1 }, text = { Text("策略组") })
            Tab(selected = subTab == 2, onClick = { subTab = 2 }, text = { Text("规则") })
        }
        when (subTab) {
            0 -> NodesTab(graph, config, state)
            1 -> GroupsTab(graph, config, state)
            else -> RulesTab(config, state)
        }
    }
}

@Composable
private fun NodesTab(graph: AppGraph, config: WispConfig, state: RunState) {
    val speed by graph.speedTester.results.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = com.wisp.app.data.AppSettings())
    var query by remember { mutableStateOf("") }
    var sortMode by remember { mutableIntStateOf(0) } // 0 原始, 1 名称, 2 延迟
    val connected = state.phase == ConnPhase.CONNECTED

    val shown = remember(config.nodes, query, sortMode, speed, state.outbounds, state.groups) {
        val filtered = config.nodes.filter {
            query.isBlank() || it.name.contains(query, ignoreCase = true) ||
                it.server.contains(query, ignoreCase = true) || it.type.contains(query, ignoreCase = true)
        }
        when (sortMode) {
            1 -> filtered.sortedBy { it.name.lowercase() }
            2 -> filtered.sortedBy { n ->
                val d = when (val st = speed[n.id]) {
                    is SpeedState.Success -> st.delayMs
                    else -> delayForNode(n.id, state.outbounds, state.groups) ?: Int.MAX_VALUE
                }
                d
            }
            else -> filtered
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                placeholder = { Text("搜索名称、协议或服务器") },
                singleLine = true,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("默认顺序", "按名称", "按延迟").forEachIndexed { i, label ->
                    FilterChip(selected = sortMode == i, onClick = { sortMode = i }, label = { Text(label) })
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { graph.controller.testNodes() }, enabled = connected, modifier = Modifier.weight(1f)) {
                    Text("全部测速")
                }
                Text(
                    if (connected) "测速走被测节点；并发 4，单项 5 秒；不会改变手选出口。"
                    else "测速需先连接 VPN（E-CORE-004）。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1.4f),
                )
            }
            Text(
                "测速地址：${settings.speedtestUrl}（自定义地址用于自动优选组与支持它的内核测速；单节点测速可能使用内核内置目标）。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.id }) { node ->
                val st = speed[node.id]
                val externalDelay = delayForNode(node.id, state.outbounds, state.groups)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(node.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        Text(
                            "${node.type.uppercase()} · ${node.server}:${node.port}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        when (st) {
                            is SpeedState.Testing -> "测速中…"
                            is SpeedState.Success -> "${st.delayMs} ms"
                            is SpeedState.Failed -> "失败"
                            else -> if (externalDelay != null) "$externalDelay ms" else "未测"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = when (st) {
                            is SpeedState.Failed -> MaterialTheme.colorScheme.error
                            is SpeedState.Success -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    TextButton(onClick = { graph.controller.testNodes(listOf(node.id)) }, enabled = connected) {
                        Text("测速")
                    }
                }
                if (speed[node.id] is SpeedState.Testing) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp))
                }
                androidx.compose.material3.HorizontalDivider()
            }
        }
    }
}

@Composable
private fun GroupsTab(graph: AppGraph, config: WispConfig, state: RunState) {
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = com.wisp.app.data.AppSettings())
    val currentId = index.currentId
    val saved = currentId?.let { settings.savedSelections[it] }.orEmpty()
    val connected = state.phase == ConnPhase.CONNECTED

    LazyColumn(Modifier.fillMaxSize().padding(vertical = 6.dp)) {
        item {
            Text(
                if (connected) "已连接：点击成员会通知内核切换，内核确认后保存手选。"
                else "未连接：点击成员仅保存手选，连接后生效。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        items(config.groups, key = { it.id }) { group ->
            val kernelGroup = state.groups.firstOrNull { it.tag == group.id }
            val actual = if (connected) resolveFromGroup(config, state.groups, group.id) else null
            val savedMember = saved[group.id]
            SectionCard(
                title = "${group.name} · ${if (group.type == GroupType.URL_TEST) "自动优选" else "手动选择"}",
            ) {
                val kernelSelected = kernelGroup?.selected
                val effectiveSelected = kernelSelected?.takeIf { it.isNotBlank() } ?: savedMember ?: group.members.firstOrNull()
                if (actual != null) {
                    InfoRow("实际走向", kernelTargetName(config, actual))
                }
                if (group.type == GroupType.URL_TEST) {
                    Text(
                        "URL：${group.url ?: "使用全局测速地址"} · 间隔 ${group.intervalSec}s · 容差 ${group.toleranceMs}ms",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                group.members.forEach { memberId ->
                    val isSelected = if (connected) kernelSelected == kernelTagOf(memberId) else effectiveSelected == memberId
                    val memberDelay = delayForNode(kernelTagOf(memberId), state.outbounds, state.groups)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = group.type == GroupType.SELECT) {
                                graph.controller.selectGroupMember(group.id, memberId)
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (group.type == GroupType.SELECT) {
                            RadioButton(selected = isSelected, onClick = { graph.controller.selectGroupMember(group.id, memberId) })
                        } else {
                            RadioButton(selected = isSelected, onClick = null, enabled = false)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(kernelTargetName(config, memberId), style = MaterialTheme.typography.bodyMedium)
                            if (memberId != kernelTargetName(config, memberId)) {
                                Text(
                                    if (config.groups.any { it.id == memberId }) "子策略组" else memberId,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (memberDelay != null) {
                            Text("$memberDelay ms", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        if (memberId == savedMember && savedMember != null) {
                            Text("  已手选", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (group.members.isEmpty()) {
                    Text("没有可用成员", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        item {
            val dns = state.appliedEffective ?: state.desiredEffective
            SectionCard("当前生效设置") {
                if (dns == null) {
                    Text("尚无有效设置", style = MaterialTheme.typography.bodySmall)
                } else {
                    InfoRow("Fake-IP", if (dns.fakeIp) "开启" else "关闭")
                    InfoRow("直连 DNS", dns.directDns)
                    InfoRow("远程 DoH", dns.remoteDoh)
                    InfoRow("分应用", when (dns.perAppMode) {
                        com.wisp.core.compile.PerAppMode.ALL -> "全部应用"
                        com.wisp.core.compile.PerAppMode.ALLOW -> "仅代理所选（${dns.allowPackages.size}）"
                        com.wisp.core.compile.PerAppMode.DISALLOW -> "排除所选（${dns.disallowPackages.size}）"
                    })
                    InfoRow("日志级别", dns.logLevel)
                }
            }
        }
    }
}

private fun kernelTagOf(memberId: String): String =
    if (memberId == com.wisp.core.model.Targets.DIRECT) "direct" else memberId

@Composable
private fun RulesTab(config: WispConfig, state: RunState) {
    LazyColumn(Modifier.fillMaxSize().padding(vertical = 6.dp)) {
        item {
            SectionCard("兜底与默认代理") {
                InfoRow("默认代理", kernelTargetName(config, config.defaultProxy))
                InfoRow("兜底 MATCH", config.rules.firstOrNull { it.type == RuleTypes.MATCH }?.let { kernelTargetName(config, it.target) } ?: "未单独设置")
                InfoRow("DNS", "Fake-IP=${if (config.dns.fakeIp) "开" else "关"} · 直连 ${config.dns.directDns} · 远程 ${config.dns.remoteDoh}")
                InfoRow("规则总数", "${config.rules.size} · 规则集 ${config.ruleSets.size}")
            }
        }
        if (config.ruleSets.isNotEmpty()) {
            item {
                SectionCard("规则集") {
                    config.ruleSets.forEach { rs ->
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Text(rs.name.ifBlank { rs.id }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                "${rs.behavior} · ${rs.format} · ${rs.url}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        item {
            Text(
                "规则按原顺序匹配，首条命中生效（FR-07）。资源在导入/更新时准备，缺失时可能跳过受影响条目并告警。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        itemsIndexed(config.rules) { idx, rule ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${idx + 1}",
                    modifier = Modifier.size(28.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        if (rule.type == RuleTypes.MATCH) RuleTypes.MATCH else "${rule.type} ${rule.value ?: ""}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (rule.noResolve == true) {
                        Text("no-resolve", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    "→ ${kernelTargetName(config, rule.target)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            androidx.compose.material3.HorizontalDivider()
        }
        if (state.runtimeWarnings.isNotEmpty()) {
            item {
                SectionCard("运行期编译提示") {
                    state.runtimeWarnings.forEach { w ->
                        Text("${w.code} ${w.message}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp))
                    }
                }
            }
        }
    }
}
