package com.wisp.app.feature.settings

import com.wisp.app.ui.*

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.core.util.NetUtil
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.wisp.app.BuildConfig
import com.wisp.app.data.AppSettings
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.core.compile.PerAppMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    graph: AppGraph,
    settings: AppSettings,
    state: RunState,
    onOpenProxy: () -> Unit,
) {
    var showPerApp by remember { mutableStateOf(false) }
    if (showPerApp) {
        PerAppScreen(graph = graph, settings = settings, onBack = { showPerApp = false })
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val kernelVersion = remember { graph.bridge.kernelVersion }
    var fakeIp by remember(settings.fakeIpOverride) { mutableStateOf(settings.fakeIpOverride) }
    var dnsDirect by remember(settings.dnsDirect) { mutableStateOf(settings.dnsDirect ?: "") }
    var dnsRemote by remember(settings.dnsRemote) { mutableStateOf(settings.dnsRemote ?: "") }
    var speedtestUrl by remember(settings.speedtestUrl) { mutableStateOf(settings.speedtestUrl) }
    var colorOsTip by remember { mutableStateOf(false) }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
    ) {
        Text(
            "设置",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )

        SectionCard("分应用代理") {
            Text(
                when (settings.perAppMode) {
                    PerAppMode.ALL -> "全部应用：除 Wisp 自身外全部进入 VPN。"
                    PerAppMode.ALLOW -> "仅代理所选：只代理所选应用；Wisp 自身不进 VPN。"
                    PerAppMode.DISALLOW -> "排除所选：除所选应用和 Wisp 自身外全部进入 VPN。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                when (settings.perAppMode) {
                    PerAppMode.ALL -> "当前无需名单"
                    PerAppMode.ALLOW -> "已选 ${settings.allowPackages.size} 个应用"
                    PerAppMode.DISALLOW -> "已排除 ${settings.disallowPackages.size} 个应用"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            if (settings.perAppMode == PerAppMode.ALLOW && settings.allowPackages.isEmpty()) {
                Text(
                    "仅代理模式下名单为空时，连接会被拒绝（E-APP-001），不会自动变成代理全部。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showPerApp = true }) { Text("选择应用与模式") }
            }
            Text(
                "更改后可在已连接时点击“应用设置”立即重载，或下次连接生效。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard("DNS") {
            Text(
                "留空继承当前配置。点击“保存 DNS 设置”后，已连接时立即应用，否则下次连接生效。Fake-IP 默认开启；开启时 A 查询在规则/全局模式按约定返回 198.18.0.0/15 虚拟地址，AAAA 等走远程真实解析。直连 DNS 默认 223.5.5.5，远程 DoH 默认 https://1.1.1.1/dns-query。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Text("Fake-IP", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = fakeIp == null, onClick = { fakeIp = null }, label = { Text("继承配置") })
                FilterChip(selected = fakeIp == true, onClick = { fakeIp = true }, label = { Text("开启") })
                FilterChip(selected = fakeIp == false, onClick = { fakeIp = false }, label = { Text("关闭") })
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = dnsDirect,
                onValueChange = { dnsDirect = it },
                label = { Text("直连 DNS（留空继承配置）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = dnsRemote,
                onValueChange = { dnsRemote = it },
                label = { Text("远程 DoH（留空继承配置）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            val applied = state.appliedEffective
            if (applied != null && state.phase == ConnPhase.CONNECTED) {
                Text(
                    "当前生效：Fake-IP=${if (applied.fakeIp) "开" else "关"} · 直连 ${applied.directDns} · 远程 ${applied.remoteDoh}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val direct = dnsDirect.trim()
                    val remote = dnsRemote.trim()
                    if (direct.isNotEmpty() && !NetUtil.isIpv4(direct)) {
                        toast("直连 DNS 请填 IPv4 地址或留空")
                        return@Button
                    }
                    if (remote.isNotEmpty() && !NetUtil.isValidHttpsUrl(remote)) {
                        toast("远程 DoH 请填 HTTPS 地址，不含账号、查询参数或片段")
                        return@Button
                    }
                    scope.launch {
                        graph.settingsStore.setDns(direct, remote, fakeIp)
                        graph.controller.reapplySettings()
                        toast(if (state.phase == ConnPhase.CONNECTED) "DNS 设置已保存并尝试应用" else "DNS 设置已保存，下次连接生效")
                    }
                }) { Text("保存 DNS 设置") }
            }
        }

        SectionCard("启动与恢复") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("切模式自动重连", style = MaterialTheme.typography.bodyLarge)
                    Text("离开直连回到规则/全局时自动连接；不覆盖用户主动断开。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = settings.autoReconnect, onCheckedChange = {
                    scope.launch { graph.settingsStore.setAutoReconnect(it) }
                })
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("开机自动连接（默认关）", style = MaterialTheme.typography.bodyLarge)
                    Text("仅在已有 VPN 授权、配置有效、非直连且系统允许时后台启动；否则保留未启动原因，不循环重试。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = settings.bootConnect, onCheckedChange = {
                    scope.launch {
                        graph.settingsStore.setBootConnect(it)
                        if (it) toast("请确保系统允许 Wisp 后台运行；开机时若无法启动会在日志中说明原因")
                    }
                })
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                        .onFailure { toast("无法打开电池优化设置") }
                }) { Text("电池优化设置") }
                OutlinedButton(onClick = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                    }.onFailure { toast("无法打开应用详情") }
                }) { Text("应用详情") }
                OutlinedButton(onClick = { colorOsTip = true }) { Text("后台运行引导") }
            }
            if (Build.MANUFACTURER.equals("OnePlus", ignoreCase = true) || Build.MANUFACTURER.equals("OPPO", ignoreCase = true) || Build.MANUFACTURER.equals("realme", ignoreCase = true)) {
                Text("检测到 ColorOS / OxygenOS 设备：请在系统设置中允许自启动、允许后台运行并把电池优化设为“不优化”。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
            }
        }

        SectionCard("测速地址") {
            OutlinedTextField(
                value = speedtestUrl,
                onValueChange = { speedtestUrl = it },
                label = { Text("测速地址") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "适用范围：配置编译出的 url-test 自动优选组，以及支持自定义 URL 的内核测试。内核单节点测速若固定使用内置 URL，则不受此项影响。留空恢复默认 ${AppSettings.DEFAULT_SPEEDTEST_URL}。重连/应用设置后生效。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Button(onClick = {
                val v = speedtestUrl.trim().ifEmpty { AppSettings.DEFAULT_SPEEDTEST_URL }
                if (v.toHttpUrlOrNull() == null) {
                    toast("请填写有效的 HTTP 或 HTTPS 测速地址")
                    return@Button
                }
                scope.launch {
                    graph.settingsStore.setSpeedtestUrl(v)
                    graph.controller.reapplySettings()
                    toast("测速地址已保存")
                }
            }) { Text("保存测速地址") }
        }

        SectionCard("日志级别") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AppSettings.LOG_LEVELS.forEach { lvl ->
                    FilterChip(
                        selected = settings.logLevel == lvl,
                        onClick = {
                            scope.launch {
                                graph.settingsStore.setLogLevel(lvl)
                                graph.controller.reapplySettings()
                                toast("日志级别已设为 $lvl（内核级别重连/应用设置后生效）")
                            }
                        },
                        label = { Text(lvl) },
                    )
                }
            }
            Text(
                "默认 info。配置编译的内核日志级别在重连/应用设置后生效，页面日志筛选即时生效。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard("关于") {
            InfoRow("应用版本", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            InfoRow("内核版本", kernelVersion.ifBlank { "未知" })
            InfoRow("许可", "GPL-3.0")
            InfoRow("源码", "随分发提供对应版本完整源码；构建入口 ./gradlew :app:assembleDebug")
            InfoRow("隐私", "无账号、无遥测、无崩溃上报；数据保存在应用私有目录，allowBackup=false。")
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = onOpenProxy) { Text("查看当前生效策略与规则") }
        }
        Spacer(Modifier.height(16.dp))
    }

    if (colorOsTip) {
        AlertDialog(
            onDismissRequest = { colorOsTip = false },
            title = { Text("ColorOS 后台运行引导") },
            text = {
                Text(
                    "1. 设置 → 应用 → 应用管理 → Wisp → 耗电管理：允许完全后台行为、允许自启动。\n" +
                        "2. 设置 → 电池 → 更多设置 → 应用电池优化：将 Wisp 设为不优化。\n" +
                        "3. 最近任务中锁定 Wisp 卡片，避免被一键清理。\n" +
                        "4. 强停应用后不会自动恢复，需要手动重新打开并连接。",
                )
            },
            confirmButton = { TextButton(onClick = { colorOsTip = false }) { Text("知道了") } },
        )
    }
}

@Composable
private fun PerAppScreen(graph: AppGraph, settings: AppSettings, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by remember(settings.perAppMode) { mutableStateOf(settings.perAppMode) }
    var allow by remember(settings.allowPackages) { mutableStateOf(settings.allowPackages) }
    var disallow by remember(settings.disallowPackages) { mutableStateOf(settings.disallowPackages) }
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { loadApps(context) }
        loading = false
    }

    val selectedSet = if (mode == PerAppMode.ALLOW) allow else disallow
    val shown = remember(apps, query) {
        if (query.isBlank()) apps else apps.filter {
            it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) { Text("← 返回设置") }
            Text("分应用名单", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        Column(Modifier.padding(horizontal = 12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = mode == PerAppMode.ALL, onClick = { mode = PerAppMode.ALL }, label = { Text("全部应用") })
                FilterChip(selected = mode == PerAppMode.ALLOW, onClick = { mode = PerAppMode.ALLOW }, label = { Text("仅代理所选") })
                FilterChip(selected = mode == PerAppMode.DISALLOW, onClick = { mode = PerAppMode.DISALLOW }, label = { Text("排除所选") })
            }
            Spacer(Modifier.height(4.dp))
            Text(
                when (mode) {
                    PerAppMode.ALL -> "全部应用进入 VPN，但排除 Wisp 自身。切换模式后下方名单保留但暂不生效。"
                    PerAppMode.ALLOW -> "仅所选应用进入 VPN（已选 ${allow.size}）。Wisp 自身不在列表中；若最终没有有效应用，连接会被拒绝并提示。"
                    PerAppMode.DISALLOW -> "除所选应用与 Wisp 自身外全部进入 VPN（已排除 ${disallow.size}）。"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("搜索应用名称或包名") },
                singleLine = true,
            )
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = {
                    scope.launch {
                        graph.settingsStore.setPerApp(mode, allow, disallow)
                        if (mode == PerAppMode.ALLOW && allow.isEmpty()) {
                            Toast.makeText(context, "名单为空，未应用；请先选择应用，原连接不会改变", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "名单已保存", Toast.LENGTH_SHORT).show()
                        }
                        graph.controller.reapplySettings()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("保存名单与模式") }
            Text(
                "保存后若已连接会立即重载内核；未连接则下次连接生效。Wisp 自身始终不进入 VPN。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(6.dp))
        if (loading) {
            Text("正在加载已安装应用…", modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it.packageName }) { app ->
                    val checked = selectedSet.contains(app.packageName)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = mode != PerAppMode.ALL) {
                                if (mode == PerAppMode.ALLOW) {
                                    allow = if (checked) allow - app.packageName else allow + app.packageName
                                } else if (mode == PerAppMode.DISALLOW) {
                                    disallow = if (checked) disallow - app.packageName else disallow + app.packageName
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            enabled = mode != PerAppMode.ALL,
                            onCheckedChange = { on ->
                                if (mode == PerAppMode.ALLOW) {
                                    allow = if (on) allow + app.packageName else allow - app.packageName
                                } else if (mode == PerAppMode.DISALLOW) {
                                    disallow = if (on) disallow + app.packageName else disallow - app.packageName
                                }
                            },
                        )
                        if (app.icon != null) {
                            Image(app.icon, contentDescription = null, modifier = Modifier.size(32.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(app.label, style = MaterialTheme.typography.bodyMedium)
                            Text(app.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

private data class AppEntry(
    val packageName: String,
    val label: String,
    val icon: androidx.compose.ui.graphics.ImageBitmap?,
)

private fun loadApps(context: android.content.Context): List<AppEntry> {
    val pm = context.packageManager
    val self = context.packageName
    val result = mutableListOf<AppEntry>()
    runCatching {
        val installed = pm.getInstalledApplications(0)
        for (info in installed) {
            if (info.packageName == self) continue
            if (!info.enabled) continue
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
            val icon = runCatching { info.loadIcon(pm).toBitmap(48, 48).asImageBitmap() }.getOrNull()
            result += AppEntry(info.packageName, label, icon)
        }
    }
    return result.sortedBy { it.label.lowercase() }
}
