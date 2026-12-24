package com.wisp.app.feature.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.BuildConfig
import com.wisp.app.data.AppEntry
import com.wisp.app.data.AppSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.util.NetUtil
import com.wisp.app.service.RunState
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.Hint
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings page (docs/preview views.js 设置): 网络 / 连接 / 外观 + 诊断 / 关于. */
@Composable
fun SettingsScreen(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    state: RunState,
    sheets: SheetController,
    onOpenProxy: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var showAbout by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var showRuntime by remember { mutableStateOf(false) }
    if (showDiagnostics) {
        DiagnosticsScreen(graph = graph, onBack = { showDiagnostics = false })
        return
    }
    if (showRuntime) {
        NetworkRuntimeScreen(
            graph = graph,
            settings = settings,
            state = state,
            sheets = sheets,
            onBack = { showRuntime = false },
        )
        return
    }
    if (showAbout) {
        AboutScreen(graph = graph, onBack = { showAbout = false }, onOpenProxy = onOpenProxy)
        return
    }
    val c = LocalWispColors.current
    val scopeLabel = when (settings.perAppMode) {
        PerAppMode.ALL -> "全部应用"
        PerAppMode.ALLOW -> "仅代理所选（${settings.allowPackages.size}）"
        PerAppMode.DISALLOW -> "排除所选（${settings.disallowPackages.size}）"
    }
    WispPage(title = "设置") {
        GroupTitle("网络", Modifier.padding(start = 0.dp, top = 0.dp))
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 16.dp)) {
            WispRow(
                title = "分应用代理",
                value = scopeLabel,
                onClick = {
                    sheets.open(SheetSpec("settings-perapp") { ctl ->
                        PerAppSheet(graph = graph, settings = settings, controller = ctl)
                    })
                },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            ToggleRow(
                title = "按网络自动分流",
                checked = settings.networkAutoScheme,
                onChange = { on ->
                    scope.launch {
                        graph.settingsStore.setNetworkAutoScheme(on)
                    }
                },
            )
            if (settings.networkAutoScheme) {
                RowDivider(Modifier.padding(horizontal = 20.dp))
                WispRow(
                    title = "Wi-Fi 分流方案",
                    value = if (settings.wifiSchemeMap.isEmpty()) "未指定" else "${settings.wifiSchemeMap.size} 条",
                    onClick = {
                        sheets.open(SheetSpec("settings-wifi-scheme") { ctl ->
                            WifiSchemeSheet(graph = graph, settings = settings, controller = ctl)
                        })
                    },
                )
                RowDivider(Modifier.padding(horizontal = 20.dp))
                WispRow(
                    title = "蜂窝网络方案",
                    value = settings.cellularScheme?.let { com.wisp.core.policy.Scheme.label(it) } ?: "沿用默认方案",
                    onClick = {
                        sheets.open(SheetSpec("settings-cellular-scheme") { ctl ->
                            CellularSchemeSheet(graph = graph, settings = settings, controller = ctl)
                        })
                    },
                )
            }
        }

        GroupTitle("连接", Modifier.padding(start = 0.dp, top = 0.dp))
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 16.dp)) {
            ToggleRow(
                title = "离开直连时自动连接",
                checked = settings.autoReconnect,
                onChange = { on ->
                    scope.launch { graph.settingsStore.setAutoReconnect(on) }
                },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            ToggleRow(
                title = "开机自动连接",
                checked = settings.bootConnect,
                onChange = { on ->
                    scope.launch {
                        graph.settingsStore.setBootConnect(on)
                    }
                },
            )
        }

        GroupTitle("外观", Modifier.padding(start = 0.dp, top = 0.dp))
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 16.dp)) {
            val themes = listOf(null to "跟随系统", false to "浅色", true to "深色")
            WispRow(
                title = "主题",
                value = themes.first { it.first == settings.darkTheme }.second,
                onClick = {
                    sheets.open(SheetSpec("settings-theme") { ctl ->
                        SheetHeader(title = "主题", controller = ctl)
                        SheetPanel {
                            themes.forEachIndexed { i, (dark, name) ->
                                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                                SheetRow(title = name, checked = settings.darkTheme == dark, onClick = {
                                    ctl.close()
                                    if (settings.darkTheme != dark) scope.launch { graph.settingsStore.setDarkTheme(dark) }
                                })
                            }
                        }
                    })
                },
            )
        }

        GroupTitle("更多与诊断", Modifier.padding(start = 0.dp, top = 0.dp))
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 16.dp)) {
            WispRow(
                title = "网络与运行",
                value = "DNS · 后台 · 日志",
                onClick = { showRuntime = true },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            WispRow(
                title = "网络诊断",
                value = "本机 · DNS · 代理 · 站点",
                onClick = { showDiagnostics = true },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            WispRow(
                title = "关于",
                value = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                onClick = { showAbout = true },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            WispRow(
                title = "查看当前生效策略与规则",
                onClick = onOpenProxy,
            )
        }
    }
}

/** Secondary entry for DNS, recovery, background running and log level (PRD §3.7 B). */
@Composable
private fun NetworkRuntimeScreen(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    state: RunState,
    sheets: SheetController,
    onBack: () -> Unit,
) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    val dnsLabel = when (settings.fakeIpOverride) {
        null -> state.desiredEffective?.let { if (it.fakeIp) "Fake-IP" else "Fake-IP 关" } ?: "继承配置"
        true -> "Fake-IP 开"
        false -> "Fake-IP 关"
    }
    WispPage(
        title = "网络与运行",
        actions = { IconTool(WispIcons.Back, "返回设置", onBack) },
    ) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 16.dp)) {
            WispRow(
                title = "DNS 解析",
                value = dnsLabel,
                onClick = {
                    sheets.open(SheetSpec("settings-dns") { ctl ->
                        DnsSheet(graph = graph, settings = settings, state = state, controller = ctl)
                    })
                },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            WispRow(
                title = "切网恢复",
                value = if (state.phase == com.wisp.app.service.ConnPhase.CONNECTED) state.recovery.settingsSummary else "自动",
                onClick = {
                    sheets.open(SheetSpec("settings-recovery") { ctl -> RecoveryStatusSheet(graph, ctl) })
                },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            WispRow(
                title = "后台运行",
                onClick = {
                    sheets.open(SheetSpec("settings-background") { ctl -> BackgroundSheet(controller = ctl) })
                },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            WispRow(
                title = "日志级别",
                value = settings.logLevel,
                onClick = {
                    sheets.open(SheetSpec("settings-log") { ctl ->
                        LogLevelSheet(graph = graph, settings = settings, controller = ctl)
                    })
                },
            )
        }
    }
}

/** DNS 解析 sheet. Empty field inherits the current profile's value. */
@Composable
private fun DnsSheet(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    state: RunState,
    controller: SheetController,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = LocalWispColors.current
    var fakeIp by remember(settings.fakeIpOverride) { mutableStateOf(settings.fakeIpOverride) }
    var dnsDirect by remember(settings.dnsDirect) { mutableStateOf(settings.dnsDirect ?: "") }
    var dnsRemote by remember(settings.dnsRemote) { mutableStateOf(settings.dnsRemote ?: "") }
    var fieldError by remember { mutableStateOf<String?>(null) }
    var errorIsDirect by remember { mutableStateOf(true) }
    val applied = state.appliedEffective
    val connected = state.phase == com.wisp.app.service.ConnPhase.CONNECTED
    val missingCn = remember(state.runtimeWarnings) {
        state.runtimeWarnings.any { it.code == com.wisp.core.model.Codes.W_COMPILE_GEOSITE_CN_MISSING }
    }

    SheetHeader(title = "DNS 解析", controller = controller)
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Text(
            when (fakeIp) {
                null -> "当前继承配置：${if (applied?.fakeIp ?: true) "Fake-IP 已开启" else "Fake-IP 已关闭"}"
                true -> "Fake-IP 已开启"
                false -> "Fake-IP 已关闭"
            },
            style = WispType.bodyStrong,
            color = c.ink,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            if (missingCn) "国内域名列表不可用，暂按默认方式解析。规则模式下，命中国内域名列表的查询使用直连解析。" else "规则模式下，命中国内域名列表的查询使用直连解析；全局模式按默认方式解析，直连时交给系统。",
            style = WispType.caption,
            color = c.mid,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(14.dp))
        Text("Fake-IP", style = WispType.label, color = c.mid)
        Spacer(Modifier.height(8.dp))
        SheetPanel {
            listOf<Pair<Boolean?, String>>(null to "继承配置", true to "开启", false to "关闭").forEachIndexed { i, (v, label) ->
                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                SheetRow(title = label, checked = fakeIp == v, onClick = { fakeIp = v })
            }
        }
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            value = dnsDirect,
            onValueChange = { dnsDirect = it; fieldError = null },
            label = { Text("直连 DNS（留空继承配置）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = settingsFieldColors(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = dnsRemote,
            onValueChange = { dnsRemote = it; fieldError = null },
            label = { Text("远程 DoH（留空继承配置）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = settingsFieldColors(),
        )
        fieldError?.let { msg ->
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(msg, style = WispType.label, color = c.warn, modifier = Modifier.weight(1f))
                RowAction("清除", onClick = {
                    if (errorIsDirect) dnsDirect = "" else dnsRemote = ""
                    fieldError = null
                })
            }
        }
        if (applied != null && connected) {
            Spacer(Modifier.height(10.dp))
            Text(
                "当前生效：Fake-IP=${if (applied.fakeIp) "开" else "关"} · 直连 ${applied.directDns} · 远程 ${applied.remoteDoh}",
                style = WispType.caption,
                color = c.mid,
            )
        }
    }
    PrimaryButton(
        text = "保存",
        onClick = {
            val direct = dnsDirect.trim()
            val remote = dnsRemote.trim()
            if (direct.isNotEmpty() && !NetUtil.isIpv4(direct)) {
                fieldError = "直连 DNS 需为 IPv4 地址或留空"
                errorIsDirect = true
                return@PrimaryButton
            }
            if (remote.isNotEmpty() && !NetUtil.isValidHttpsUrl(remote)) {
                fieldError = "远程 DoH 需为 HTTPS 地址（不含账号与参数）"
                errorIsDirect = false
                return@PrimaryButton
            }
            scope.launch {
                graph.settingsStore.setDns(direct, remote, fakeIp)
                graph.controller.reapplySettings()
                controller.close()
            }
        },
        modifier = Modifier.padding(top = 16.dp),
    )
    SheetHint("留空继承当前配置。已连接时保存会重载内核，否则下次连接生效。")
}

@Composable
private fun BackgroundSheet(controller: SheetController) {
    val context = LocalContext.current
    val c = LocalWispColors.current
    val colorOs = Build.MANUFACTURER.equals("OnePlus", true) ||
        Build.MANUFACTURER.equals("OPPO", true) ||
        Build.MANUFACTURER.equals("realme", true) ||
        Build.MANUFACTURER.contains("color", true)
    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    SheetHeader(title = "后台运行", controller = controller)
    SheetPanel {
        Column(Modifier.padding(20.dp)) {
            Text("锁屏后经常断开？", style = WispType.bodyStrong, color = c.ink)
            Spacer(Modifier.height(6.dp))
            Text(
                "在系统设置里找到 Wisp 的电池用量，允许后台运行。若系统限制自启动，再检查应用启动管理。",
                style = WispType.label,
                color = c.mid,
                lineHeight = 22.sp,
            )
            Spacer(Modifier.height(12.dp))
            Text("1. 设置 → 应用 → Wisp → 电池：允许后台运行（不优化）。\n2. 应用启动管理：允许自启动与关联启动。\n3. 最近任务中锁定 Wisp，避免被一键清理。\n4. 强停应用后不会自动恢复，需要手动重新打开并连接。", style = WispType.caption, color = c.mid, lineHeight = 21.sp)
            if (colorOs) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "检测到 OPPO / OnePlus / realme 设备：请在耗电管理里允许完全后台行为与自启动。",
                    style = WispType.caption,
                    color = c.warn,
                    lineHeight = 20.sp,
                )
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RowAction("电池优化设置", {
            runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { toast("无法打开电池优化设置") }
        }, color = c.accent)
        RowAction("应用详情", {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }.onFailure { toast("无法打开应用详情") }
        }, color = c.accent)
    }
}

@Composable
private fun LogLevelSheet(graph: com.wisp.app.AppGraph, settings: AppSettings, controller: SheetController) {
    val scope = rememberCoroutineScope()
    SheetHeader(title = "日志级别", controller = controller)
    SheetPanel {
        AppSettings.LOG_LEVELS.forEachIndexed { index, lvl ->
            if (index > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = lvl,
                subtitle = when (lvl) {
                    "trace" -> "最详细，适合排查问题"
                    "debug" -> "调试信息"
                    "info" -> "默认；连接、规则与更新记录"
                    "warn" -> "仅警告与错误"
                    else -> "仅错误"
                },
                checked = settings.logLevel == lvl,
                onClick = {
                    scope.launch {
                        graph.settingsStore.setLogLevel(lvl)
                        graph.controller.reapplySettings()
                        controller.close()
                    }
                },
            )
        }
    }
    SheetHint("内核日志级别将在重连或应用设置后生效。")
}

@Composable
private fun AboutScreen(
    graph: com.wisp.app.AppGraph,
    onBack: () -> Unit,
    onOpenProxy: () -> Unit,
) {
    val kernelVersion = remember { graph.bridge.kernelVersion }
    androidx.activity.compose.BackHandler(onBack = onBack)
    WispPage(
        title = "关于",
        actions = { IconTool(WispIcons.Back, "返回设置", onBack) },
    ) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 16.dp)) {
            AboutLine("应用版本", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            RowDivider(Modifier.padding(horizontal = 20.dp))
            AboutLine("内核版本", kernelVersion.ifBlank { "未知" })
            RowDivider(Modifier.padding(horizontal = 20.dp))
            AboutLine("许可", "GPL-3.0")
            RowDivider(Modifier.padding(horizontal = 20.dp))
            AboutLine("源码", "随分发提供对应版本完整源码；构建入口 ./gradlew :app:assembleDebug")
            RowDivider(Modifier.padding(horizontal = 20.dp))
            AboutLine("隐私", "无账号、无遥测、无崩溃上报；数据保存在应用私有目录，allowBackup=false。")
        }
        LaterButton("查看当前生效策略与规则", onOpenProxy)
    }
}

@Composable
private fun AboutLine(label: String, value: String) {
    val c = LocalWispColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 13.dp)) {
        Text(label, style = WispType.caption, color = c.mid)
        Spacer(Modifier.height(4.dp))
        Text(value, style = WispType.body, color = c.ink, lineHeight = 22.sp)
    }
}

/** 分应用代理 sheet: mode switch + searchable app list with bounded height. */
@Composable
private fun PerAppSheet(graph: com.wisp.app.AppGraph, settings: AppSettings, controller: SheetController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = LocalWispColors.current
    var mode by remember(settings.perAppMode) { mutableStateOf(settings.perAppMode) }
    var allow by remember(settings.allowPackages) { mutableStateOf(settings.allowPackages) }
    var disallow by remember(settings.disallowPackages) { mutableStateOf(settings.disallowPackages) }
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var saveError by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { com.wisp.app.data.loadInstalledApps(context) }
        loading = false
    }

    val selectedSet = if (mode == PerAppMode.ALLOW) allow else disallow
    val shown = remember(apps, query) {
        if (query.isBlank()) apps else apps.filter {
            it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
        }
    }

    SheetHeader(title = "分应用代理", controller = controller)
    SheetPanel {
        Column(Modifier.padding(20.dp)) {
            Text(
                when (mode) {
                    PerAppMode.ALL -> "当前范围：全部应用"
                    PerAppMode.ALLOW -> "当前范围：仅代理所选（${allow.size}）"
                    PerAppMode.DISALLOW -> "当前范围：排除所选（${disallow.size}）"
                },
                style = WispType.bodyStrong,
                color = c.ink,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                when (mode) {
                    PerAppMode.ALL -> "除 Wisp 自身外，所有应用都进入 VPN。"
                    PerAppMode.ALLOW -> "仅所选应用进入 VPN；Wisp 自身不在列表中。"
                    PerAppMode.DISALLOW -> "除所选应用与 Wisp 自身外，其余应用进入 VPN。"
                },
                style = WispType.caption,
                color = c.mid,
                lineHeight = 20.sp,
            )
            if (mode == PerAppMode.ALLOW && allow.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "名单为空，保存后不会应用，原连接不变。请先选择应用。",
                    style = WispType.caption,
                    color = c.warn,
                    lineHeight = 20.sp,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        SheetPanel {
            listOf(
                Triple(PerAppMode.ALL, "全部应用", "所有应用进入 VPN"),
                Triple(PerAppMode.ALLOW, "仅代理所选", "仅所选应用进入 VPN"),
                Triple(PerAppMode.DISALLOW, "排除所选", "排除所选应用，其余进入 VPN"),
            ).forEachIndexed { i, (m, title, sub) ->
                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                SheetRow(title = title, subtitle = sub, checked = mode == m, onClick = {
                    mode = m
                    saveError = false
                })
            }
        }
        RowDivider(Modifier.padding(horizontal = 20.dp))
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("搜索应用名称或包名", color = c.quiet) },
                singleLine = true,
                colors = settingsFieldColors(),
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(Modifier.height(6.dp))
            if (loading) {
                Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmallSpinner()
                    Spacer(Modifier.width(8.dp))
                    Text("正在加载已安装应用…", style = WispType.label, color = c.mid)
                }
            } else if (shown.isEmpty()) {
                Text("没有匹配的应用。", style = WispType.label, color = c.mid, modifier = Modifier.padding(vertical = 12.dp))
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    items(shown, key = { it.packageName }) { app ->
                        val checked = selectedSet.contains(app.packageName)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    enabled = mode != PerAppMode.ALL,
                                    role = Role.Checkbox,
                                ) {
                                    if (mode == PerAppMode.ALLOW) {
                                        allow = if (checked) allow - app.packageName else allow + app.packageName
                                    } else if (mode == PerAppMode.DISALLOW) {
                                        disallow = if (checked) disallow - app.packageName else disallow + app.packageName
                                    }
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (checked && mode != PerAppMode.ALL) c.accent else Color.Transparent)
                                    .border(
                                        1.5.dp,
                                        if (checked && mode != PerAppMode.ALL) c.accent else c.quiet.copy(alpha = if (mode == PerAppMode.ALL) 0.35f else 1f),
                                        RoundedCornerShape(6.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (checked && mode != PerAppMode.ALL) {
                                    Icon(WispIcons.Check, contentDescription = "已选择", tint = c.onAccent, modifier = Modifier.size(15.dp))
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            if (app.icon != null) {
                                Image(app.icon, contentDescription = null, modifier = Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)))
                                Spacer(Modifier.width(10.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(app.label, style = WispType.body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(2.dp))
                                Text(app.packageName, style = WispType.caption, color = c.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        RowDivider()
                    }
                }
            }
        }
    }
    if (saveError) {
        com.wisp.app.ui.IssueRow(
            text = "名单为空，未应用",
            actionLabel = "全部应用",
            onAction = { mode = PerAppMode.ALL; saveError = false },
        )
    }
    PrimaryButton(
        text = "保存",
        onClick = {
            if (mode == PerAppMode.ALLOW && allow.isEmpty()) {
                saveError = true
                return@PrimaryButton
            }
            scope.launch {
                graph.settingsStore.setPerApp(mode, allow, disallow)
                graph.controller.reapplySettings()
                controller.close()
            }
        },
        modifier = Modifier.padding(top = 14.dp),
    )
    SheetHint("Wisp 自身始终不进入 VPN；保存后若已连接会立即重载内核，否则下次连接生效。")
}

@Composable
private fun settingsFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = LocalWispColors.current.ink,
    unfocusedTextColor = LocalWispColors.current.ink,
    focusedContainerColor = LocalWispColors.current.panel,
    unfocusedContainerColor = LocalWispColors.current.panel,
    focusedBorderColor = LocalWispColors.current.accent,
    unfocusedBorderColor = LocalWispColors.current.edge,
    focusedLabelColor = LocalWispColors.current.accent,
    unfocusedLabelColor = LocalWispColors.current.mid,
    cursorColor = LocalWispColors.current.accent,
)
