package com.wisp.app.feature.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.wisp.app.BuildConfig
import com.wisp.app.data.AppEntry
import com.wisp.app.data.AppSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.util.NetUtil
import com.wisp.app.service.RunState
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalAppStrings
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.RowSymbol
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispEmptyRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLoadingRow
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.rowPressFeedback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    state: RunState,
    sheets: SheetController,
    onBack: (() -> Unit)? = null,
    onSubPageActive: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showAccount by rememberSaveable { mutableStateOf(false) }
    var showNetworkControl by rememberSaveable { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showRuntime by rememberSaveable { mutableStateOf(false) }
    var showPolicyTransfer by rememberSaveable { mutableStateOf(false) }
    var showNetworkScenes by rememberSaveable { mutableStateOf(false) }
    val accountState by graph.accountStore.state.collectAsStateWithLifecycle()
    val accountAvailable = graph.cloudService.isServiceConfigured || accountState.session != null
    val inSubPage = showAccount || showNetworkControl || showNetworkScenes || showDiagnostics || showRuntime || showPolicyTransfer || showAbout
    androidx.compose.runtime.DisposableEffect(inSubPage) {
        onSubPageActive(inSubPage)
        onDispose { onSubPageActive(false) }
    }
    val sceneState by graph.networkSceneStore.state.collectAsStateWithLifecycle()
    if (showAccount) {
        com.wisp.app.feature.account.AccountScreen(
            graph = graph,
            sheets = sheets,
            onBack = { showAccount = false },
        )
        return
    }
    if (showNetworkScenes) {
        NetworkScenesScreen(
            graph = graph,
            state = state,
            sheets = sheets,
            onBack = { showNetworkScenes = false },
        )
        return
    }
    if (showDiagnostics) {
        DiagnosticsScreen(graph = graph, sheets = sheets, onBack = { showDiagnostics = false })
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
    if (showPolicyTransfer) {
        PolicyTransferScreen(
            graph = graph,
            sheets = sheets,
            onBack = { showPolicyTransfer = false },
        )
        return
    }
    if (showNetworkControl) {
        NetworkControlScreen(
            graph = graph,
            settings = settings,
            state = state,
            sheets = sheets,
            onOpenAccount = { showAccount = true },
            onOpenDiagnostics = { showDiagnostics = true },
            onOpenPolicyTransfer = { showPolicyTransfer = true },
            onBack = { showNetworkControl = false },
        )
        return
    }
    if (showAbout) {
        AboutScreen(graph = graph) { showAbout = false }
        return
    }
    val c = LocalWispColors.current
    val s = LocalAppStrings.current
    WispPage(title = s.settingsTitle, onBack = onBack) {
        if (accountAvailable) {
            com.wisp.app.feature.account.AccountSettingsCard(
                accountState = accountState,
                onClick = { showAccount = true },
                modifier = Modifier.padding(bottom = 14.dp),
            )
        }

        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
            ) {
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = s.tr("工作台模式", "Workspace Mode"),
                        style = WispType.bodyStrong,
                        color = c.ink,
                    )
                    Text(
                        text = if (settings.expertMode) {
                            s.tr("已解锁内核调优、网络场景、链式代理与规则集", "Kernel tuning, scenes, proxy chains & rule sets active")
                        } else {
                            s.tr("标准极简视图，随时一键切换专家模式", "Clean default view; switch to Expert anytime")
                        },
                        style = WispType.caption,
                        color = c.mid,
                    )
                }
                com.wisp.app.ui.WispSegment(
                    options = listOf(s.tr("标准模式", "Standard"), s.tr("专家模式", "Expert")),
                    selectedIndex = if (settings.expertMode) 1 else 0,
                    onSelect = { idx ->
                        val next = idx == 1
                        if (next != settings.expertMode) {
                            scope.launch { graph.settingsStore.setExpertMode(next) }
                        }
                    },
                )
            }
        }

        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            WispRow(
                title = s.networkControl,
                leading = { RowSymbol(WispIcons.Shield, tint = c.mid) },
                onClick = { showNetworkControl = true },
            )
            AnimatedVisibility(
                visible = settings.expertMode,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column {
                    InsetDivider(start = 52.dp)
                    WispRow(
                        title = s.networkRuntime,
                        leading = { RowSymbol(WispIcons.Layers, tint = c.mid) },
                        onClick = { showRuntime = true },
                    )
                    InsetDivider(start = 52.dp)
                    val sceneValue = when {
                        !sceneState.enabled -> s.tr("已关闭", "Off")
                        state.activeSceneName != null -> state.activeSceneName!!
                        sceneState.scenes.isEmpty() -> s.tr("未配置", "Not configured")
                        else -> s.tr("${sceneState.scenes.count { it.enabled }} 个场景", "${sceneState.scenes.count { it.enabled }} active")
                    }
                    WispRow(
                        title = s.networkScenes,
                        value = sceneValue,
                        leading = { RowSymbol(WispIcons.Wifi, tint = c.mid) },
                        onClick = { showNetworkScenes = true },
                    )
                }
            }
        }

        Panel(padding = PaddingValues(0.dp)) {
            WispRow(
                title = s.appearanceAndLayout,
                leading = { RowSymbol(if (c.dark) WispIcons.Moon else WispIcons.Sun, tint = c.mid) },
                onClick = {
                    sheets.open(SheetSpec("settings-appearance") { ctl ->
                        AppearanceSheet(graph = graph, settings = settings, controller = ctl)
                    })
                },
            )
            InsetDivider(start = 52.dp)
            WispRow(
                title = s.languageLabel,
                value = s.languageValueLabel(settings.language),
                leading = { RowSymbol(WispIcons.Globe, tint = c.mid) },
                onClick = {
                    sheets.open(SheetSpec("settings-language") { ctl ->
                        LanguageSheet(graph = graph, settings = settings, controller = ctl)
                    })
                },
            )
            InsetDivider(start = 52.dp)
            val updateState by graph.updateCoordinator.state.collectAsStateWithLifecycle()
            val availVer = updateState.availableRelease?.versionName
            WispRow(
                title = s.aboutTitle,
                value = if (availVer != null) "${s.newVersionPrefix}$availVer" else BuildConfig.VERSION_NAME,
                valueColor = if (availVer != null) c.accent else c.mid,
                leading = { RowSymbol(WispIcons.Info, tint = c.mid) },
                onClick = { showAbout = true },
            )
        }
    }
}

@Composable
private fun LanguageSheet(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    controller: SheetController,
) {
    val s = LocalAppStrings.current
    val liveSettings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = settings)
    val options = listOf(
        AppSettings.LANG_SYSTEM to s.languageSystem,
        AppSettings.LANG_ZH to s.languageZh,
        AppSettings.LANG_EN to s.languageEn,
    )
    SheetHeader(title = s.languageLabel, controller = controller)
    SheetPanel {
        options.forEachIndexed { idx, (code, label) ->
            if (idx > 0) InsetDivider(16.dp)
            SheetRow(
                title = label,
                checked = liveSettings.language == code,
                onClick = {
                    if (liveSettings.language != code) {
                        // Closing the sheet disposes its scope immediately when animations are off.
                        graph.scope.launch {
                            try {
                                graph.settingsStore.setLanguage(code)
                            } catch (_: java.io.IOException) {
                                val message = if (s.isEnglish) "Could not save language" else "未能保存语言设置"
                                Toast.makeText(graph.app, message, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    controller.close()
                },
            )
        }
    }
}

@Composable
private fun AppearanceSheet(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val s = LocalAppStrings.current
    val scope = rememberCoroutineScope()
    val liveSettings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = settings)
    val themes = listOf(null to s.tr("跟随系统", "System"), false to s.tr("浅色", "Light"), true to s.tr("深色", "Dark"))
    val swatchMap = mapOf(
        AppSettings.ACCENT_BLUE to Color(0xFF0A66E6),
        AppSettings.ACCENT_CYAN to Color(0xFF0891B2),
        AppSettings.ACCENT_SLATE to Color(0xFF334155),
        AppSettings.ACCENT_AMBER to Color(0xFFD97706),
    )

    SheetHeader(title = s.appearanceAndLayout, controller = controller)

    WispSegment(
        options = themes.map { it.second },
        selectedIndex = themes.indexOfFirst { it.first == liveSettings.darkTheme }.coerceAtLeast(0),
        onSelect = { idx ->
            val target = themes[idx].first
            if (target != liveSettings.darkTheme) scope.launch { graph.settingsStore.setDarkTheme(target) }
        },
        modifier = Modifier.padding(bottom = 14.dp),
    )

    com.wisp.app.ui.GroupTitle(s.tr("强调色", "Accent Color"), top = 0.dp, bottom = 6.dp)
    SheetPanel {
        AppSettings.ACCENT_THEMES.forEachIndexed { i, (key, _) ->
            if (i > 0) InsetDivider(16.dp)
            SheetRow(
                title = com.wisp.app.ui.AppLang.accentLabel(key, s.isEnglish),
                checked = liveSettings.accentTheme == key,
                leading = {
                    Box(
                        Modifier
                            .size(16.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(swatchMap[key] ?: c.accent),
                    )
                },
                onClick = {
                    if (liveSettings.accentTheme != key) {
                        scope.launch { graph.settingsStore.setAccentTheme(key) }
                    }
                },
            )
        }
    }

    com.wisp.app.ui.GroupTitle(s.tr("首页布局", "Home Layout"), top = 14.dp, bottom = 6.dp)
    SheetPanel {
        SheetRow(
            title = s.tr("编排首页卡片", "Customize Dashboard Cards"),
            trailing = { com.wisp.app.ui.Chevron() },
            onClick = {
                controller.open(SheetSpec("dashboard-layout-editor") { ctl ->
                    com.wisp.app.feature.home.DashboardLayoutSheet(
                        graph = graph,
                        settings = liveSettings,
                        controller = ctl,
                    )
                })
            },
        )
        InsetDivider(16.dp)
        ToggleRow(
            title = s.tr("首页出口信息", "Hero Egress IP"),
            checked = AppSettings.CARD_HERO_EGRESS !in liveSettings.hiddenDashboardCards,
            onChange = { show ->
                val next = if (show) liveSettings.hiddenDashboardCards - AppSettings.CARD_HERO_EGRESS
                else liveSettings.hiddenDashboardCards + AppSettings.CARD_HERO_EGRESS
                scope.launch { graph.settingsStore.setHiddenDashboardCards(next) }
            },
        )
    }

    com.wisp.app.ui.GroupTitle(s.tr("代理列表视图", "Proxy List Style"), top = 14.dp, bottom = 6.dp)
    WispSegment(
        options = listOf(s.tr("双列卡片", "2-Column Grid"), s.tr("紧凑列表", "Compact List")),
        selectedIndex = if (liveSettings.compactNodeList) 1 else 0,
        onSelect = { idx ->
            val compact = idx == 1
            if (compact != liveSettings.compactNodeList) {
                scope.launch { graph.settingsStore.setCompactNodeList(compact) }
            }
        },
    )
}

/** Dedicated Network & Control subpage matching NetworkRuntimeScreen's clean scalable layout (v2.2.2). */
@Composable
private fun NetworkControlScreen(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    state: RunState,
    sheets: SheetController,
    onOpenAccount: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenPolicyTransfer: () -> Unit,
    onBack: () -> Unit,
) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    val c = LocalWispColors.current
    val s = LocalAppStrings.current
    val accountState by graph.accountStore.state.collectAsStateWithLifecycle()
    val scopeLabel = when (settings.perAppMode) {
        PerAppMode.ALL -> s.tr("全部", "All Apps")
        PerAppMode.ALLOW -> s.tr("仅代理 ${settings.allowPackages.size} 个", "Allow ${settings.allowPackages.size}")
        PerAppMode.DISALLOW -> s.tr("已排除 ${settings.disallowPackages.size} 个", "Bypass ${settings.disallowPackages.size}")
    }
    val cloudValue = when {
        accountState.session != null -> accountState.session!!.username
        graph.cloudService.isServiceConfigured -> s.tr("未登录", "Not signed in")
        else -> s.tr("未配置", "Not configured")
    }
    WispPage(
        title = s.networkControl,
        onBack = onBack,
    ) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            WispRow(
                title = s.tr("代理范围", "Per-App Proxy"),
                value = scopeLabel,
                valueColor = if (settings.perAppMode == PerAppMode.ALL) c.mid else c.accent,
                leading = { RowSymbol(WispIcons.Shield, tint = c.mid) },
                onClick = {
                    sheets.open(SheetSpec("settings-perapp") { ctl ->
                        PerAppSheet(graph, settings, state.phase == com.wisp.app.service.ConnPhase.CONNECTED, ctl)
                    })
                },
            )
        }

        Panel(padding = PaddingValues(0.dp)) {
            WispRow(
                title = s.tr("云端同步", "Cloud Sync"),
                value = cloudValue,
                valueColor = if (accountState.session != null) c.accent else c.mid,
                leading = { RowSymbol(WispIcons.Devices, tint = c.mid) },
                onClick = onOpenAccount,
            )
            InsetDivider(start = 52.dp)
            WispRow(
                title = s.tr("网络诊断", "Diagnostics"),
                leading = { RowSymbol(WispIcons.Radar, tint = c.mid) },
                onClick = onOpenDiagnostics,
            )
            InsetDivider(start = 52.dp)
            WispRow(
                title = s.tr("策略迁移", "Backup & Transfer"),
                leading = { RowSymbol(WispIcons.Transfer, tint = c.mid) },
                onClick = onOpenPolicyTransfer,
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
    val s = LocalAppStrings.current
    val scope = rememberCoroutineScope()
    val dnsLabel = when (settings.fakeIpOverride) {
        null -> state.desiredEffective?.let { if (it.fakeIp) "Fake-IP" else s.tr("Fake-IP 关", "Fake-IP Off") } ?: s.tr("继承配置", "Profile default")
        true -> s.tr("Fake-IP 开", "Fake-IP On")
        false -> s.tr("Fake-IP 关", "Fake-IP Off")
    }
    WispPage(
        title = s.networkRuntime,
        onBack = onBack,
    ) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            ToggleRow(
                title = s.tr("节点异常自动切换", "Auto-Failover on Node Error"),
                checked = settings.autoFailover,
                onChange = { on ->
                    scope.launch { graph.settingsStore.setAutoFailover(on) }
                },
            )
            InsetDivider(16.dp)
            ToggleRow(
                title = s.tr("离开直连时自动连接", "Auto-Connect Leaving Direct"),
                checked = settings.autoReconnect,
                onChange = { on ->
                    scope.launch { graph.settingsStore.setAutoReconnect(on) }
                },
            )
            InsetDivider(16.dp)
            ToggleRow(
                title = s.tr("开机自动连接", "Auto-Connect on Boot"),
                checked = settings.bootConnect,
                onChange = { on ->
                    scope.launch {
                        graph.settingsStore.setBootConnect(on)
                    }
                },
            )
        }

        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            val liveLan = state.appliedEffective.takeIf { state.phase == com.wisp.app.service.ConnPhase.CONNECTED }
            val lanActive = liveLan?.allowLan ?: settings.allowLan
            WispRow(
                title = s.tr("局域网共享", "LAN Proxy Sharing"),
                subtitle = if (lanActive) s.tr("HTTP / SOCKS5  端口 ${liveLan?.mixedPort ?: settings.mixedPort}", "HTTP / SOCKS5  Port ${liveLan?.mixedPort ?: settings.mixedPort}") else null,
                value = when {
                    !lanActive -> s.tr("已关闭", "Off")
                    liveLan == null -> s.tr("连接后开启", "When connected")
                    else -> s.tr("已开启", "On")
                },
                onClick = {
                    sheets.open(SheetSpec("settings-lan") { ctl ->
                        LanShareSheet(graph = graph, settings = settings, controller = ctl)
                    })
                },
            )
            InsetDivider(16.dp)
            WispRow(
                title = s.tr("DNS 解析", "DNS Settings"),
                value = dnsLabel,
                onClick = {
                    sheets.open(SheetSpec("settings-dns") { ctl ->
                        DnsSheet(graph = graph, settings = settings, controller = ctl)
                    })
                },
            )
            InsetDivider(16.dp)
            val tunSummary = buildString {
                append(settings.tunStack.uppercase())
                append("  MTU ")
                append(settings.tunMtu)
                if (!settings.ipv6Enabled) append(s.tr("  仅 IPv4", "  IPv4 only"))
            }
            WispRow(
                title = s.tr("内核与 TUN", "Core & TUN"),
                value = tunSummary,
                onClick = {
                    sheets.open(SheetSpec("settings-engine") { ctl ->
                        EngineTuningSheet(graph = graph, settings = settings, controller = ctl)
                    })
                },
            )
            InsetDivider(16.dp)
            WispRow(
                title = s.tr("本地 Host 映射", "Local Hosts"),
                value = if (settings.customHosts.isEmpty()) s.tr("未配置", "None") else s.tr("${settings.customHosts.size} 条", "${settings.customHosts.size}"),
                onClick = {
                    sheets.open(SheetSpec("settings-hosts") { ctl ->
                        LocalHostsSheet(graph = graph, settings = settings, controller = ctl)
                    })
                },
            )
            InsetDivider(16.dp)
            WispRow(
                title = s.tr("切网恢复", "Network Recovery"),
                value = if (state.phase == com.wisp.app.service.ConnPhase.CONNECTED) state.recovery.settingsSummary else s.tr("自动", "Auto"),
                onClick = {
                    sheets.open(SheetSpec("settings-recovery") { ctl -> RecoveryStatusSheet(graph, ctl) })
                },
            )
            InsetDivider(16.dp)
            WispRow(
                title = s.tr("后台运行", "Background Keep-Alive"),
                onClick = {
                    sheets.open(SheetSpec("settings-background") { ctl -> BackgroundSheet(controller = ctl) })
                },
            )
            InsetDivider(16.dp)
            WispRow(
                title = s.tr("日志级别", "Log Level"),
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

/** TUN stack, MTU and IPv6 kernel tuning sheet (v2.0.0). */
@Composable
private fun EngineTuningSheet(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val s = LocalAppStrings.current
    val scope = rememberCoroutineScope()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val connected = state.phase == com.wisp.app.service.ConnPhase.CONNECTED
    var saving by remember { mutableStateOf(false) }
    var tunStack by remember(settings.tunStack) { mutableStateOf(settings.tunStack) }
    var mtuText by remember(settings.tunMtu) { mutableStateOf(settings.tunMtu.toString()) }
    var ipv6Enabled by remember(settings.ipv6Enabled) { mutableStateOf(settings.ipv6Enabled) }
    var fakeIpV6 by remember(settings.fakeIpV6) { mutableStateOf(settings.fakeIpV6) }
    var error by remember { mutableStateOf<String?>(null) }

    val stacks = listOf(
        com.wisp.core.compile.EffectiveSettings.TUN_STACK_GVISOR to "gVisor",
        com.wisp.core.compile.EffectiveSettings.TUN_STACK_MIXED to "Mixed",
        com.wisp.core.compile.EffectiveSettings.TUN_STACK_SYSTEM to "System",
    )

    SheetHeader(title = s.tr("内核与 TUN", "Core & TUN"), controller = controller)
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
        Text(s.tr("TUN 协议栈", "TUN Stack"), style = WispType.label, color = c.mid)
        Spacer(Modifier.height(8.dp))
        WispSegment(
            options = stacks.map { it.second },
            selectedIndex = stacks.indexOfFirst { it.first == tunStack }.coerceAtLeast(0),
            onSelect = { tunStack = stacks[it].first; error = null },
        )
        Spacer(Modifier.height(14.dp))
        WispTextField(
            value = mtuText,
            onValueChange = { v -> mtuText = v.filter { it.isDigit() }.take(4); error = null },
            label = "TUN MTU",
            placeholder = s.tr("1280–9000，默认 1500", "1280–9000, default 1500"),
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            listOf(1280, 1500, 4064, 9000).forEach { preset ->
                com.wisp.app.ui.ChoiceChip(
                    text = preset.toString(),
                    selected = mtuText.toIntOrNull() == preset,
                    onClick = { mtuText = preset.toString(); error = null },
                )
            }
        }
    }

    Spacer(Modifier.height(14.dp))
    SheetPanel {
        ToggleRow(
            title = s.tr("IPv6 流量支持", "IPv6 Traffic"),
            checked = ipv6Enabled,
            onChange = { on ->
                ipv6Enabled = on
                if (!on) fakeIpV6 = false
            },
        )
        if (ipv6Enabled) {
            InsetDivider(16.dp)
            ToggleRow(
                title = "Fake-IP IPv6",
                checked = fakeIpV6,
                onChange = { fakeIpV6 = it },
            )
        }
    }

    error?.let { msg ->
        Text(msg, style = WispType.caption, color = c.warn, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
    }

    val mtuVal = mtuText.toIntOrNull()
    val changed = tunStack != settings.tunStack || mtuVal != settings.tunMtu ||
        ipv6Enabled != settings.ipv6Enabled || fakeIpV6 != settings.fakeIpV6
    if (changed) {
        PrimaryButton(
            text = if (connected) s.tr("保存并重载", "Save & Reload") else s.tr("保存", "Save"),
            busy = saving,
            onClick = {
                if (mtuVal == null || mtuVal !in 1280..9000) {
                    error = s.tr("MTU 需在 1280 到 9000 之间", "MTU must be between 1280 and 9000")
                    return@PrimaryButton
                }
                saving = true
                error = null
                scope.launch {
                    val failure = graph.controller.saveNetworkSettings {
                        it.copy(
                            tunStack = tunStack,
                            tunMtu = mtuVal,
                            ipv6Enabled = ipv6Enabled,
                            fakeIpV6 = ipv6Enabled && fakeIpV6,
                        )
                    }
                    saving = false
                    if (failure == null) controller.close() else error = failure
                }
            },
            modifier = Modifier.padding(top = 14.dp),
        )
    }
}

/** DNS 解析 sheet. Empty field inherits the current profile's value. */
@Composable
private fun DnsSheet(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    controller: SheetController,
) {
    val s = LocalAppStrings.current
    val scope = rememberCoroutineScope()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    var saving by remember { mutableStateOf(false) }
    val c = LocalWispColors.current
    var fakeIp by remember(settings.fakeIpOverride) { mutableStateOf(settings.fakeIpOverride) }
    var dnsDirect by remember(settings.dnsDirect) { mutableStateOf(settings.dnsDirect ?: "") }
    var dnsRemote by remember(settings.dnsRemote) { mutableStateOf(settings.dnsRemote ?: "") }
    var fieldError by remember { mutableStateOf<String?>(null) }
    var errorIsDirect by remember { mutableStateOf<Boolean?>(null) }
    val applied = state.appliedEffective
    val connected = state.phase == com.wisp.app.service.ConnPhase.CONNECTED
    val missingCn = remember(state.runtimeWarnings) {
        state.runtimeWarnings.any { it.code == com.wisp.core.model.Codes.W_COMPILE_GEOSITE_CN_MISSING }
    }

    SheetHeader(title = s.tr("DNS 解析", "DNS Settings"), controller = controller)
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Text("Fake-IP", style = WispType.label, color = c.mid)
        Spacer(Modifier.height(8.dp))
        val options = listOf(null, true, false)
        WispSegment(
            options = listOf(s.tr("跟随配置", "Profile"), s.tr("开启", "On"), s.tr("关闭", "Off")),
            selectedIndex = options.indexOf(fakeIp), onSelect = { fakeIp = options[it] },
        )
        if (missingCn) {
            Text(s.tr("国内域名列表不可用，已改用默认解析", "CN domain list unavailable; using fallback DNS"), style = WispType.caption, color = c.warn,
                modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(12.dp))
        WispTextField(
            value = dnsDirect,
            onValueChange = { dnsDirect = it; fieldError = null },
            label = s.tr("直连 DNS", "Direct DNS"),
            placeholder = s.tr("留空跟随配置，如 223.5.5.5、https:// 或 tls://", "Blank for profile default (e.g. 223.5.5.5, https://, tls://)"),
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            AppSettings.DIRECT_DNS_PRESETS.forEach { (label, ip) ->
                com.wisp.app.ui.ChoiceChip(
                    text = label,
                    selected = dnsDirect.trim() == ip,
                    onClick = { dnsDirect = ip; fieldError = null },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        WispTextField(
            value = dnsRemote,
            onValueChange = { dnsRemote = it; fieldError = null },
            label = s.tr("远程 DoH", "Remote DoH"),
            placeholder = s.tr("留空跟随配置，如 https://dns.google/dns-query", "Blank for profile default (e.g. https://dns.google/dns-query)"),
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            AppSettings.REMOTE_DOH_PRESETS.forEach { (label, url) ->
                com.wisp.app.ui.ChoiceChip(
                    text = label,
                    selected = dnsRemote.trim() == url,
                    onClick = { dnsRemote = url; fieldError = null },
                )
            }
        }
        fieldError?.let { msg ->
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(msg, style = WispType.label, color = c.warn, modifier = Modifier.weight(1f))
                errorIsDirect?.let { direct ->
                    RowAction(s.tr("清除", "Clear"), onClick = {
                        if (direct) dnsDirect = "" else dnsRemote = ""
                        fieldError = null
                    })
                }
            }
        }
        if (applied != null && connected) {
            Spacer(Modifier.height(10.dp))
            Text(
                "Fake-IP ${if (applied.fakeIp) s.tr("开", "On") else s.tr("关", "Off")}  ${applied.directDns}  ${com.wisp.app.data.hostOfUrl(applied.remoteDoh) ?: s.tr("默认", "Default")}",
                style = WispType.caption,
                color = c.mid,
            )
        }
    }
    val changed = dnsDirect.trim() != settings.dnsDirect.orEmpty() ||
        dnsRemote.trim() != settings.dnsRemote.orEmpty() || fakeIp != settings.fakeIpOverride
    if (changed) PrimaryButton(
        text = if (connected) s.tr("保存并重载", "Save & Reload") else s.tr("保存", "Save"),
        busy = saving,
        onClick = {
            val direct = dnsDirect.trim()
            val remote = dnsRemote.trim()
            if (direct.isNotEmpty() && !NetUtil.isValidDirectDns(direct)) {
                fieldError = s.tr("直连 DNS 需为 IPv4、DoH (https://) 或 DoT (tls://) 地址", "Direct DNS must be IPv4, DoH (https://), or DoT (tls://)")
                errorIsDirect = true
                return@PrimaryButton
            }
            if (remote.isNotEmpty() && !NetUtil.isValidHttpsUrl(remote)) {
                fieldError = s.tr("远程 DoH 需为 HTTPS 地址（不含账号与参数）", "Remote DoH must be a clean HTTPS URL")
                errorIsDirect = false
                return@PrimaryButton
            }
            fieldError = null
            errorIsDirect = null
            saving = true
            val override = fakeIp
            scope.launch {
                val failure = graph.controller.saveNetworkSettings {
                    it.copy(dnsDirect = direct.ifBlank { null }, dnsRemote = remote.ifBlank { null }, fakeIpOverride = override)
                }
                saving = false
                if (failure == null) controller.close() else fieldError = failure
            }
        },
        modifier = Modifier.padding(top = 16.dp),
    )
}

@Composable
private fun LanShareSheet(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    var saving by remember { mutableStateOf(false) }
    val connected = state.phase == com.wisp.app.service.ConnPhase.CONNECTED
    var enabled by remember(settings.allowLan) { mutableStateOf(settings.allowLan) }
    var portText by remember(settings.mixedPort) { mutableStateOf(settings.mixedPort.toString()) }
    var portError by remember { mutableStateOf<String?>(null) }
    val applied = state.appliedEffective.takeIf { connected }
    val sharing = applied?.allowLan == true
    var lanIps by remember { mutableStateOf(emptyList<String>()) }
    // The sheet can stay open through DHCP renewals and Wi-Fi/hotspot changes.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, sharing, state.recovery.networkLabel) {
        lanIps = emptyList()
        if (!sharing) return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                lanIps = withContext(Dispatchers.IO) { com.wisp.app.data.LanAddressResolver.localIpv4Addresses() }
                delay(5_000)
            }
        }
    }

    val s = LocalAppStrings.current
    SheetHeader(
        title = s.tr("局域网共享", "LAN Proxy Sharing"),
        controller = controller,
    )
    SheetPanel {
        ToggleRow(
            title = s.tr("允许局域网接入", "Allow LAN Connections"),
            subtitle = if (connected && state.activeSceneLanOverride != null) {
                s.tr(
                    "全局默认  当前场景${if (sharing) "已开启" else "已关闭"}共享",
                    "Global default; current scene ${if (sharing) "enabled" else "disabled"} LAN",
                )
            } else null,
            checked = enabled,
            enabled = !saving,
            onChange = { enabled = it },
        )
    }
    Spacer(Modifier.height(12.dp))
    WispTextField(
        value = portText,
        onValueChange = { v -> portText = v.filter { it.isDigit() }.take(5); portError = null },
        label = s.tr("混合代理端口", "Mixed Proxy Port"),
        placeholder = s.tr("默认 7890，范围 1024–65535", "Default 7890 (1024–65535)"),
    )
    portError?.let { msg ->
        Text(msg, style = WispType.caption, color = c.warn, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
    }

    if (applied != null && sharing) {
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            val portNum = applied.mixedPort
            if (lanIps.isEmpty()) {
                WispEmptyRow(s.tr("当前未检测到 Wi-Fi 或热点局域网地址", "No Wi-Fi or hotspot LAN address detected"))
            } else {
                lanIps.take(3).forEachIndexed { idx, ip ->
                    if (idx > 0) InsetDivider(16.dp)
                    val addr = "$ip:$portNum"
                    SheetRow(
                        title = addr,
                        subtitle = s.tr("点击复制并在其他设备填入 HTTP 或 SOCKS5 代理", "Tap to copy as HTTP or SOCKS5 proxy address"),
                        value = s.tr("复制", "Copy"),
                        valueColor = c.accent,
                        onClick = {
                            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Wisp LAN Proxy", addr))
                            Toast.makeText(context, s.tr("已复制 $addr", "Copied $addr"), Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }
        }
    }

    val changed = enabled != settings.allowLan || portText.toIntOrNull() != settings.mixedPort
    if (changed) {
        PrimaryButton(
            text = if (connected) s.tr("保存并重载", "Save & Reload") else s.tr("保存", "Save"),
            busy = saving,
            onClick = {
                val p = portText.toIntOrNull()
                if (p == null || p !in 1024..65535) {
                    portError = s.tr("端口号需在 1024 到 65535 之间", "Port must be between 1024 and 65535")
                    return@PrimaryButton
                }
                if (!LocalNetworkOptions.validPort(p)) {
                    portError = s.tr("该端口由内核测速占用，请更换端口", "Reserved for internal probing; choose another port")
                    return@PrimaryButton
                }
                saving = true
                val allow = enabled
                scope.launch {
                    portError = graph.controller.saveNetworkSettings { it.copy(allowLan = allow, mixedPort = p) }
                    saving = false
                    if (portError == null) controller.close()
                }
            },
            modifier = Modifier.padding(top = 14.dp),
        )
    }
}

@Composable
private fun LocalHostsSheet(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    var saving by remember { mutableStateOf(false) }
    val connected = state.phase == com.wisp.app.service.ConnPhase.CONNECTED
    val liveSettings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = settings)
    val hosts = liveSettings.customHosts
    var domain by remember { mutableStateOf("") }
    var ip by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val s = LocalAppStrings.current
    SheetHeader(
        title = s.tr("本地 Host 映射", "Local Hosts"),
        controller = controller,
    )
    WispTextField(
        value = domain,
        onValueChange = { domain = it; error = null },
        label = s.tr("域名", "Domain"),
        placeholder = "nas.home",
    )
    Spacer(Modifier.height(10.dp))
    WispTextField(
        value = ip,
        onValueChange = { ip = it; error = null },
        label = s.tr("目标 IP", "Target IP"),
        placeholder = "192.168.1.10",
    )
    error?.let { msg ->
        Text(msg, style = WispType.caption, color = c.warn, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
    }
    PrimaryButton(
        text = if (connected) s.tr("添加并重载", "Add & Reload") else s.tr("添加映射", "Add Mapping"),
        enabled = domain.isNotBlank() && ip.isNotBlank(),
        busy = saving,
        onClick = {
            val d = LocalNetworkOptions.host(domain)
            val targetIp = LocalNetworkOptions.address(ip)
            if (d == null) {
                error = s.tr("请输入有效域名", "Enter a valid domain")
                return@PrimaryButton
            }
            if (targetIp == null) {
                error = s.tr("请输入有效的 IPv4 或 IPv6 地址", "Enter a valid IPv4 or IPv6 address")
                return@PrimaryButton
            }
            saving = true
            scope.launch {
                error = graph.controller.saveNetworkSettings { it.copy(customHosts = it.customHosts + (d to targetIp)) }
                saving = false
                if (error == null) {
                    domain = ""
                    ip = ""
                }
            }
        },
        modifier = Modifier.padding(top = 12.dp),
    )

    Spacer(Modifier.height(14.dp))
    SheetPanel {
        if (hosts.isEmpty()) {
            WispEmptyRow(s.tr("尚未添加本地 Host 映射", "No local host mappings yet"))
        } else {
            hosts.entries.sortedBy { it.key }.forEachIndexed { idx, (h, v) ->
                if (idx > 0) InsetDivider(16.dp)
                SheetRow(
                    title = h,
                    subtitle = v,
                    value = s.tr("删除", "Remove"),
                    valueColor = c.red,
                    onClick = {
                        if (!saving) {
                            saving = true
                            scope.launch {
                                error = graph.controller.saveNetworkSettings { it.copy(customHosts = it.customHosts - h) }
                                saving = false
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun BackgroundSheet(controller: SheetController) {
    val s = LocalAppStrings.current
    val context = LocalContext.current
    val colorOs = Build.MANUFACTURER.equals("OnePlus", true) ||
        Build.MANUFACTURER.equals("OPPO", true) ||
        Build.MANUFACTURER.equals("realme", true) ||
        Build.MANUFACTURER.contains("color", true)
    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    SheetHeader(title = s.tr("后台运行", "Background Keep-Alive"), controller = controller)
    SheetPanel {
        WispRow(title = s.tr("电池优化", "Battery Optimization"), subtitle = s.tr("允许 Wisp 在后台运行", "Allow Wisp to run reliably in background"), onClick = {
            runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { toast(s.tr("无法打开电池优化设置", "Could not open battery settings")) }
        })
        InsetDivider(16.dp)
        WispRow(title = s.tr("应用详情", "App Info"), subtitle = if (colorOs) s.tr("允许自启动和完全后台行为", "Allow auto-launch and unrestricted background") else null, onClick = {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }.onFailure { toast(s.tr("无法打开应用详情", "Could not open app info")) }
        })
    }
}

@Composable
private fun LogLevelSheet(graph: com.wisp.app.AppGraph, settings: AppSettings, controller: SheetController) {
    val s = LocalAppStrings.current
    val scope = rememberCoroutineScope()
    SheetHeader(title = s.tr("日志级别", "Log Level"), controller = controller)
    SheetPanel {
        AppSettings.LOG_LEVELS.forEachIndexed { index, lvl ->
            if (index > 0) InsetDivider(16.dp)
            SheetRow(
                title = when (lvl) {
                    "trace" -> s.tr("全部记录", "Trace")
                    "debug" -> s.tr("调试", "Debug")
                    "info" -> s.tr("常规", "Info")
                    "warn" -> s.tr("警告与错误", "Warnings & Errors")
                    else -> s.tr("仅错误", "Errors Only")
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

/** 代理范围 sheet: mode switch + searchable app list with bounded height. */
@Composable
internal fun PerAppSheet(graph: com.wisp.app.AppGraph, settings: AppSettings, connected: Boolean, controller: SheetController) {
    val s = LocalAppStrings.current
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

    SheetHeader(title = s.tr("代理范围", "Per-App Proxy"), controller = controller)
    SheetPanel {
        listOf(
            PerAppMode.ALL to s.tr("全部应用", "All Apps"),
            PerAppMode.ALLOW to s.tr("仅代理所选", "Allow Selected"),
            PerAppMode.DISALLOW to s.tr("排除所选", "Bypass Selected"),
        ).forEachIndexed { i, (item, title) ->
            if (i > 0) InsetDivider(16.dp)
            SheetRow(
                title = title, checked = mode == item,
                value = if (needsApps && mode == item) s.tr("已选 ${selectedSet.size}", "${selectedSet.size} selected") else null,
                onClick = { mode = item; query = "" },
            )
        }
    }
    if (needsApps) SheetPanel(modifier = Modifier.padding(top = 12.dp)) {
        Column(Modifier.padding(top = 12.dp)) {
            WispSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = s.tr("搜索应用名或包名", "Search app name or package"),
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(6.dp))
            if (loading) {
                WispLoadingRow(s.tr("加载已安装应用…", "Loading installed apps…"))
            } else if (shown.isEmpty()) {
                WispEmptyRow(s.tr("没有匹配的应用", "No matching apps"))
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    items(shown, key = { it.packageName }) { app ->
                        val checked = selectedSet.contains(app.packageName)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 54.dp)
                                .rowPressFeedback(
                                    role = Role.Checkbox,
                                    checked = checked,
                                    onClick = {
                                        if (mode == PerAppMode.ALLOW) {
                                            allow = if (checked) allow - app.packageName else allow + app.packageName
                                        } else if (mode == PerAppMode.DISALLOW) {
                                            disallow = if (checked) disallow - app.packageName else disallow + app.packageName
                                        }
                                    },
                                )
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(20.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (checked) c.accent else Color.Transparent)
                                    .border(
                                        1.25.dp,
                                        if (checked) c.accent else c.quiet,
                                        RoundedCornerShape(6.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (checked) {
                                    Icon(WispIcons.Check, contentDescription = s.tr("已选择", "Selected"), tint = c.onAccent, modifier = Modifier.size(13.dp))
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
                        InsetDivider(48.dp)
                    }
                }
            }
        }
    }
    val valid = mode != PerAppMode.ALLOW || allow.isNotEmpty()
    val changed = mode != settings.perAppMode || allow != settings.allowPackages || disallow != settings.disallowPackages
    if (!valid) SheetHint(s.tr("至少选择一个应用", "Select at least one app"))
    if (changed) {
        PrimaryButton(
            text = if (connected) s.tr("保存并重载", "Save & Reload") else s.tr("保存", "Save"), enabled = valid,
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
