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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.wisp.app.BuildConfig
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Settings page (docs/preview views.js 设置): 网络 / 连接 / 外观 + 诊断 / 关于. */
@Composable
fun SettingsScreen(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    state: RunState,
    sheets: SheetController,
    onOpenProxy: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAbout by remember { mutableStateOf(false) }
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
    val dnsLabel = when (settings.fakeIpOverride) {
        null -> state.desiredEffective?.let { if (it.fakeIp) "Fake-IP" else "Fake-IP 关" } ?: "继承配置"
        true -> "Fake-IP 开"
        false -> "Fake-IP 关"
    }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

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
            WispRow(
                title = "DNS 解析",
                value = dnsLabel,
                onClick = {
                    sheets.open(SheetSpec("settings-dns") { ctl ->
                        DnsSheet(graph = graph, settings = settings, state = state, controller = ctl)
                    })
                },
            )
        }

        GroupTitle("连接", Modifier.padding(start = 0.dp, top = 0.dp))
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 16.dp)) {
            ToggleRow(
                title = "离开直连时自动连接",
                subtitle = "只从直连切回规则或全局时生效；不会覆盖你主动断开。",
                checked = settings.autoReconnect,
                onChange = { on ->
                    scope.launch { graph.settingsStore.setAutoReconnect(on) }
                },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            ToggleRow(
                title = "开机自动连接",
                subtitle = "需已授权 VPN、配置有效且非直连；无法启动时在日志说明原因，不循环重试。",
                checked = settings.bootConnect,
                onChange = { on ->
                    scope.launch {
                        graph.settingsStore.setBootConnect(on)
                        if (on) toast("请确保系统允许 Wisp 后台运行；开机时若无法启动会在日志中说明原因")
                    }
                },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            WispRow(
                title = "后台运行",
                subtitle = "锁屏后容易断开时检查电池与自启动设置",
                onClick = {
                    sheets.open(SheetSpec("settings-background") { ctl ->
                        BackgroundSheet(controller = ctl)
                    })
                },
            )
        }

        GroupTitle("外观", Modifier.padding(start = 0.dp, top = 0.dp))
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 16.dp)) {
            val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
            val darkOn = settings.darkTheme ?: systemDark
            ToggleRow(
                title = "深色模式",
                subtitle = if (settings.darkTheme == null) "当前跟随系统；切换后会记住你的选择。" else "已手动选择，切换后会记住你的选择。",
                checked = darkOn,
                onChange = { on ->
                    scope.launch { graph.settingsStore.setDarkTheme(on) }
                },
            )
            if (settings.darkTheme != null) {
                RowDivider(Modifier.padding(horizontal = 20.dp))
                WispRow(
                    title = "恢复跟随系统",
                    subtitle = "清除手动选择的外观",
                    onClick = {
                        scope.launch { graph.settingsStore.setDarkTheme(null) }
                    },
                )
            }
        }

        GroupTitle("诊断与关于", Modifier.padding(start = 0.dp, top = 0.dp))
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 16.dp)) {
            WispRow(
                title = "测速地址",
                value = settings.speedtestUrl,
                onClick = {
                    sheets.open(SheetSpec("settings-speed") { ctl ->
                        SpeedtestSheet(graph = graph, settings = settings, controller = ctl)
                    })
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
        Hint("Wisp 无账号、无遥测、无崩溃上报；配置与日志保存在应用私有目录。")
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
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DnsChip("继承配置", fakeIp == null) { fakeIp = null }
            DnsChip("开启", fakeIp == true) { fakeIp = true }
            DnsChip("关闭", fakeIp == false) { fakeIp = false }
        }
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            value = dnsDirect,
            onValueChange = { dnsDirect = it },
            label = { Text("直连 DNS（留空继承配置）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = settingsFieldColors(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = dnsRemote,
            onValueChange = { dnsRemote = it },
            label = { Text("远程 DoH（留空继承配置）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = settingsFieldColors(),
        )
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
        text = "保存 DNS 设置",
        onClick = {
            val direct = dnsDirect.trim()
            val remote = dnsRemote.trim()
            if (direct.isNotEmpty() && !NetUtil.isIpv4(direct)) {
                Toast.makeText(context, "直连 DNS 请填 IPv4 地址或留空", Toast.LENGTH_SHORT).show()
                return@PrimaryButton
            }
            if (remote.isNotEmpty() && !NetUtil.isValidHttpsUrl(remote)) {
                Toast.makeText(context, "远程 DoH 请填 HTTPS 地址，不含账号、查询参数或片段", Toast.LENGTH_SHORT).show()
                return@PrimaryButton
            }
            scope.launch {
                graph.settingsStore.setDns(direct, remote, fakeIp)
                graph.controller.reapplySettings()
                Toast.makeText(
                    context,
                    if (connected) "DNS 设置已保存并尝试应用" else "DNS 设置已保存，下次连接生效",
                    Toast.LENGTH_SHORT,
                ).show()
                controller.close()
            }
        },
        modifier = Modifier.padding(top = 16.dp),
    )
    SheetHint("留空继承当前配置。保存后若已连接会立即重载内核，否则下次连接生效。默认直连 DNS 223.5.5.5，远程 DoH https://1.1.1.1/dns-query。")
}

@Composable
private fun DnsChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalWispColors.current
    Box(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) c.focus else c.track)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = WispType.label,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) c.accent else c.ink,
        )
    }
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
    SheetHint("部分系统需要手动允许自启动；Wisp 不会尝试绕过系统限制。")
}

@Composable
private fun SpeedtestSheet(graph: com.wisp.app.AppGraph, settings: AppSettings, controller: SheetController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = LocalWispColors.current
    var url by remember(settings.speedtestUrl) { mutableStateOf(settings.speedtestUrl) }
    SheetHeader(title = "测速地址", controller = controller)
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("测速地址（留空恢复默认）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = settingsFieldColors(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "适用范围：配置编译出的 url-test 自动优选组，以及支持自定义 URL 的内核测试。内核单节点测速若固定使用内置 URL，则不受此项影响。留空恢复默认 ${AppSettings.DEFAULT_SPEEDTEST_URL}。重连/应用设置后生效。",
            style = WispType.caption,
            color = c.mid,
            lineHeight = 20.sp,
        )
    }
    PrimaryButton(
        text = "保存测速地址",
        onClick = {
            val v = url.trim().ifEmpty { AppSettings.DEFAULT_SPEEDTEST_URL }
            if (v.toHttpUrlOrNull() == null) {
                Toast.makeText(context, "请填写有效的 HTTP 或 HTTPS 测速地址", Toast.LENGTH_SHORT).show()
                return@PrimaryButton
            }
            scope.launch {
                graph.settingsStore.setSpeedtestUrl(v)
                graph.controller.reapplySettings()
                Toast.makeText(context, "测速地址已保存", Toast.LENGTH_SHORT).show()
                controller.close()
            }
        },
        modifier = Modifier.padding(top = 16.dp),
    )
}

@Composable
private fun LogLevelSheet(graph: com.wisp.app.AppGraph, settings: AppSettings, controller: SheetController) {
    val context = LocalContext.current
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
                        Toast.makeText(context, "日志级别已设为 $lvl（内核级别重连/应用设置后生效）", Toast.LENGTH_SHORT).show()
                        controller.close()
                    }
                },
            )
        }
    }
    SheetHint("默认 info。配置编译的内核日志级别在重连/应用设置后生效，页面日志筛选即时生效。")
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DnsChip("全部应用", mode == PerAppMode.ALL) { mode = PerAppMode.ALL }
                DnsChip("仅代理所选", mode == PerAppMode.ALLOW) { mode = PerAppMode.ALLOW }
                DnsChip("排除所选", mode == PerAppMode.DISALLOW) { mode = PerAppMode.DISALLOW }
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
    PrimaryButton(
        text = "保存名单与模式",
        onClick = {
            scope.launch {
                graph.settingsStore.setPerApp(mode, allow, disallow)
                Toast.makeText(
                    context,
                    if (mode == PerAppMode.ALLOW && allow.isEmpty()) "名单为空，未应用；请先选择应用，原连接不会改变" else "名单已保存",
                    Toast.LENGTH_LONG,
                ).show()
                graph.controller.reapplySettings()
                controller.close()
            }
        },
        modifier = Modifier.padding(top = 14.dp),
    )
    SheetHint("Wisp 自身始终不进入 VPN；保存后若已连接会立即重载内核，否则下次连接生效。名单为空时连接会被拒绝，不会自动变成代理全部。")
}

private data class AppEntry(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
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
