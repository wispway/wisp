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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.BuildConfig
import com.wisp.app.data.AppEntry
import com.wisp.app.data.AppSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.util.NetUtil
import com.wisp.app.service.RunState
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.RowIconBadge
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
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    state: RunState,
    sheets: SheetController,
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
        AboutScreen(graph = graph, onBack = { showAbout = false })
        return
    }
    val scopeLabel = when (settings.perAppMode) {
        PerAppMode.ALL -> "全部应用"
        PerAppMode.ALLOW -> "仅选 ${settings.allowPackages.size} 个"
        PerAppMode.DISALLOW -> "排除 ${settings.disallowPackages.size} 个"
    }
    val c = LocalWispColors.current
    WispPage(title = "设置") {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            WispRow(
                title = "代理范围",
                value = scopeLabel,
                leading = { RowIconBadge(WispIcons.AppIcon, tint = c.accent, containerColor = c.focus) },
                onClick = {
                    sheets.open(SheetSpec("settings-perapp") { ctl ->
                        PerAppSheet(graph, settings, state.phase == com.wisp.app.service.ConnPhase.CONNECTED, ctl)
                    })
                },
            )
            InsetDivider(start = 56.dp)
            ToggleRow(
                title = "按网络自动分流",
                leading = { RowIconBadge(WispIcons.Wifi, tint = c.mid, containerColor = c.neutralBg) },
                checked = settings.networkAutoScheme,
                onChange = { on ->
                    scope.launch {
                        graph.settingsStore.setNetworkAutoScheme(on)
                    }
                },
            )
            if (settings.networkAutoScheme) {
                InsetDivider(start = 56.dp)
                WispRow(
                    title = "Wi-Fi 分流方案",
                    value = if (settings.wifiSchemeMap.isEmpty()) "未指定" else "${settings.wifiSchemeMap.size} 条",
                    onClick = {
                        sheets.open(SheetSpec("settings-wifi-scheme") { ctl ->
                            WifiSchemeSheet(graph = graph, settings = settings, controller = ctl)
                        })
                    },
                )
                InsetDivider(start = 16.dp)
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

        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            val themes = listOf(null to "跟随系统", false to "浅色", true to "深色")
            WispRow(
                title = "主题",
                value = themes.first { it.first == settings.darkTheme }.second,
                leading = { RowIconBadge(if (c.dark) WispIcons.Moon else WispIcons.Sun, tint = c.mid, containerColor = c.neutralBg) },
                onClick = {
                    sheets.open(SheetSpec("settings-theme") { ctl ->
                        SheetHeader(title = "主题", controller = ctl)
                        SheetPanel {
                            themes.forEachIndexed { i, (dark, name) ->
                                if (i > 0) InsetDivider(start = 16.dp)
                                SheetRow(title = name, checked = settings.darkTheme == dark, onClick = {
                                    ctl.close()
                                    if (settings.darkTheme != dark) scope.launch { graph.settingsStore.setDarkTheme(dark) }
                                })
                            }
                        }
                    })
                },
            )
            InsetDivider(start = 56.dp)
            WispRow(
                title = "网络与运行",
                leading = { RowIconBadge(WispIcons.Layers, tint = c.mid, containerColor = c.neutralBg) },
                onClick = { showRuntime = true },
            )
            InsetDivider(start = 56.dp)
            WispRow(
                title = "网络诊断",
                leading = { RowIconBadge(WispIcons.Shield, tint = c.mid, containerColor = c.neutralBg) },
                onClick = { showDiagnostics = true },
            )
        }
        Panel(padding = PaddingValues(0.dp)) {
            WispRow(
                title = "关于",
                value = BuildConfig.VERSION_NAME,
                leading = { RowIconBadge(WispIcons.Globe, tint = c.mid, containerColor = c.neutralBg) },
                onClick = { showAbout = true },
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
    val scope = rememberCoroutineScope()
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
        Text("Fake-IP", style = WispType.label, color = c.mid)
        Spacer(Modifier.height(8.dp))
        val options = listOf(null, true, false)
        WispSegment(
            options = listOf("跟随配置", "开启", "关闭"),
            selectedIndex = options.indexOf(fakeIp), onSelect = { fakeIp = options[it] },
        )
        if (missingCn) {
            Text("国内域名列表不可用，已改用默认解析", style = WispType.caption, color = c.warn,
                modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            value = dnsDirect,
            onValueChange = { dnsDirect = it; fieldError = null },
            label = { Text("直连 DNS") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = settingsFieldColors(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = dnsRemote,
            onValueChange = { dnsRemote = it; fieldError = null },
            label = { Text("远程 DoH") },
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
                "当前：Fake-IP ${if (applied.fakeIp) "开" else "关"} · ${applied.directDns} · ${com.wisp.app.data.hostOfUrl(applied.remoteDoh) ?: "默认"}",
                style = WispType.caption,
                color = c.mid,
            )
        }
    }
    val changed = dnsDirect.trim() != settings.dnsDirect.orEmpty() ||
        dnsRemote.trim() != settings.dnsRemote.orEmpty() || fakeIp != settings.fakeIpOverride
    if (changed) PrimaryButton(
        text = if (connected) "保存并重载" else "保存",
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
    SheetHint("留空跟随配置。")
}

@Composable
private fun BackgroundSheet(controller: SheetController) {
    val context = LocalContext.current
    val colorOs = Build.MANUFACTURER.equals("OnePlus", true) ||
        Build.MANUFACTURER.equals("OPPO", true) ||
        Build.MANUFACTURER.equals("realme", true) ||
        Build.MANUFACTURER.contains("color", true)
    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    SheetHeader(title = "后台运行", controller = controller)
    SheetPanel {
        WispRow(title = "电池优化", subtitle = "允许 Wisp 在后台运行", onClick = {
            runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { toast("无法打开电池优化设置") }
        })
        RowDivider(Modifier.padding(horizontal = 20.dp))
        WispRow(title = "应用详情", subtitle = if (colorOs) "允许自启动和完全后台行为" else null, onClick = {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }.onFailure { toast("无法打开应用详情") }
        })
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
                title = when (lvl) {
                    "trace" -> "全部记录"
                    "debug" -> "调试"
                    "info" -> "常规"
                    "warn" -> "警告与错误"
                    else -> "仅错误"
                },
                value = lvl,
                checked = settings.logLevel == lvl,
                onClick = {
                    if (lvl == settings.logLevel) {
                        controller.close()
                        return@SheetRow
                    }
                    scope.launch {
                        graph.settingsStore.setLogLevel(lvl)
                        graph.controller.reapplySettings()
                        controller.close()
                    }
                },
            )
        }
    }
}

@Composable
private fun AboutScreen(
    graph: com.wisp.app.AppGraph,
    onBack: () -> Unit,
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
            AboutLine("源码", "随分发提供对应版本源码")
            RowDivider(Modifier.padding(horizontal = 20.dp))
            AboutLine("隐私", "数据仅存本机，不上传使用记录或崩溃报告。")
        }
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

/** 代理范围 sheet: mode switch + searchable app list with bounded height. */
@Composable
internal fun PerAppSheet(graph: com.wisp.app.AppGraph, settings: AppSettings, connected: Boolean, controller: SheetController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = LocalWispColors.current
    var mode by remember(settings.perAppMode) { mutableStateOf(settings.perAppMode) }
    var allow by remember(settings.allowPackages) { mutableStateOf(settings.allowPackages) }
    var disallow by remember(settings.disallowPackages) { mutableStateOf(settings.disallowPackages) }
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    val needsApps = mode != PerAppMode.ALL
    LaunchedEffect(needsApps) {
        if (!needsApps || !loading) return@LaunchedEffect
        apps = withContext(Dispatchers.IO) { com.wisp.app.data.loadInstalledApps(context) }
        loading = false
    }

    val selectedSet = if (mode == PerAppMode.ALLOW) allow else disallow
    val shown = remember(apps, query) {
        if (query.isBlank()) apps else apps.filter {
            it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
        }
    }

    SheetHeader(title = "代理范围", controller = controller)
    SheetPanel {
        listOf(
            PerAppMode.ALL to "全部应用",
            PerAppMode.ALLOW to "仅代理所选",
            PerAppMode.DISALLOW to "排除所选",
        ).forEachIndexed { i, (item, title) ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = title, checked = mode == item,
                value = if (needsApps && mode == item) "已选 ${selectedSet.size}" else null,
                onClick = { mode = item; query = "" },
            )
        }
    }
    if (needsApps) SheetPanel(modifier = Modifier.padding(top = 12.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            WispSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索应用名或包名",
            )
            Spacer(Modifier.height(6.dp))
            if (loading) {
                Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    SmallSpinner()
                    Spacer(Modifier.width(8.dp))
                    Text("加载中…", style = WispType.label, color = c.mid)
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
                                    .background(if (checked) c.accent else Color.Transparent)
                                    .border(
                                        1.5.dp,
                                        if (checked) c.accent else c.quiet,
                                        RoundedCornerShape(6.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (checked) {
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
    val valid = mode != PerAppMode.ALLOW || allow.isNotEmpty()
    val changed = mode != settings.perAppMode || allow != settings.allowPackages || disallow != settings.disallowPackages
    if (!valid) SheetHint("至少选择一个应用。")
    if (changed) {
        PrimaryButton(
            text = if (connected) "保存并重载" else "保存", enabled = valid,
            onClick = {
                scope.launch {
                    graph.settingsStore.setPerApp(mode, allow, disallow)
                    graph.controller.reapplySettings()
                    controller.close()
                }
            },
            modifier = Modifier.padding(top = 14.dp),
        )
    }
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
