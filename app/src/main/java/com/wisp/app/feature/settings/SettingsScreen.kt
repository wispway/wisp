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

        Panel(padding = PaddingValues(14.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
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
    val scope = rememberCoroutineScope()
    val liveSettings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = settings)
    val themes = listOf(null to "跟随系统", false to "浅色", true to "深色")
    val swatchMap = mapOf(
        AppSettings.ACCENT_BLUE to Color(0xFF0A66E6),
        AppSettings.ACCENT_CYAN to Color(0xFF0891B2),
        AppSettings.ACCENT_SLATE to Color(0xFF334155),
        AppSettings.ACCENT_AMBER to Color(0xFFD97706),
    )

    SheetHeader(title = "外观与布局", controller = controller)

    WispSegment(
        options = themes.map { it.second },
        selectedIndex = themes.indexOfFirst { it.first == liveSettings.darkTheme }.coerceAtLeast(0),
        onSelect = { idx ->
            val target = themes[idx].first
            if (target != liveSettings.darkTheme) scope.launch { graph.settingsStore.setDarkTheme(target) }
        },
        modifier = Modifier.padding(bottom = 14.dp),
    )

    com.wisp.app.ui.GroupTitle("强调色", top = 0.dp, bottom = 6.dp)
    SheetPanel {
        AppSettings.ACCENT_THEMES.forEachIndexed { i, (key, label) ->
            if (i > 0) InsetDivider(16.dp)
            SheetRow(
                title = label,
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

    com.wisp.app.ui.GroupTitle("首页布局", top = 14.dp, bottom = 6.dp)
    SheetPanel {
        SheetRow(
            title = "编排首页卡片",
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
            title = "首页出口信息",
            checked = AppSettings.CARD_HERO_EGRESS !in liveSettings.hiddenDashboardCards,
            onChange = { show ->
                val next = if (show) liveSettings.hiddenDashboardCards - AppSettings.CARD_HERO_EGRESS
                else liveSettings.hiddenDashboardCards + AppSettings.CARD_HERO_EGRESS
                scope.launch { graph.settingsStore.setHiddenDashboardCards(next) }
            },
        )
    }

    com.wisp.app.ui.GroupTitle("代理列表视图", top = 14.dp, bottom = 6.dp)
    WispSegment(
        options = listOf("双列卡片", "紧凑列表"),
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
    val accountState by graph.accountStore.state.collectAsStateWithLifecycle()
    val scopeLabel = when (settings.perAppMode) {
        PerAppMode.ALL -> "全部"
        PerAppMode.ALLOW -> "仅代理 ${settings.allowPackages.size} 个"
        PerAppMode.DISALLOW -> "已排除 ${settings.disallowPackages.size} 个"
    }
    val cloudValue = when {
        accountState.session != null -> accountState.session!!.username
        graph.cloudService.isServiceConfigured -> "未登录"
        else -> "未配置"
    }
    WispPage(
        title = "网络与控制",
        onBack = onBack,
    ) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            WispRow(
                title = "代理范围",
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
                title = "云端同步",
                value = cloudValue,
                valueColor = if (accountState.session != null) c.accent else c.mid,
                leading = { RowSymbol(WispIcons.Devices, tint = c.mid) },
                onClick = onOpenAccount,
            )
            InsetDivider(start = 52.dp)
            WispRow(
                title = "网络诊断",
                leading = { RowSymbol(WispIcons.Radar, tint = c.mid) },
                onClick = onOpenDiagnostics,
            )
            InsetDivider(start = 52.dp)
            WispRow(
                title = "策略迁移",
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
    val scope = rememberCoroutineScope()
    val dnsLabel = when (settings.fakeIpOverride) {
        null -> state.desiredEffective?.let { if (it.fakeIp) "Fake-IP" else "Fake-IP 关" } ?: "继承配置"
        true -> "Fake-IP 开"
        false -> "Fake-IP 关"
    }
    WispPage(
        title = "网络与运行",
        onBack = onBack,
    ) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            ToggleRow(
                title = "节点异常自动切换",
                checked = settings.autoFailover,
                onChange = { on ->
                    scope.launch { graph.settingsStore.setAutoFailover(on) }
                },
            )
            InsetDivider(16.dp)
            ToggleRow(
                title = "离开直连时自动连接",
                checked = settings.autoReconnect,
                onChange = { on ->
                    scope.launch { graph.settingsStore.setAutoReconnect(on) }
                },
            )
            InsetDivider(16.dp)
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

        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            val liveLan = state.appliedEffective.takeIf { state.phase == com.wisp.app.service.ConnPhase.CONNECTED }
            val lanActive = liveLan?.allowLan ?: settings.allowLan
            WispRow(
                title = "局域网共享",
                subtitle = if (lanActive) "HTTP / SOCKS5  端口 ${liveLan?.mixedPort ?: settings.mixedPort}" else null,
                value = when {
                    !lanActive -> "已关闭"
                    liveLan == null -> "连接后开启"
                    else -> "已开启"
                },
                onClick = {
                    sheets.open(SheetSpec("settings-lan") { ctl ->
                        LanShareSheet(graph = graph, settings = settings, controller = ctl)
                    })
                },
            )
            InsetDivider(16.dp)
            WispRow(
                title = "DNS 解析",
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
                if (!settings.ipv6Enabled) append("  仅 IPv4")
            }
            WispRow(
                title = "内核与 TUN",
                value = tunSummary,
                onClick = {
                    sheets.open(SheetSpec("settings-engine") { ctl ->
                        EngineTuningSheet(graph = graph, settings = settings, controller = ctl)
                    })
                },
            )
            InsetDivider(16.dp)
            WispRow(
                title = "本地 Host 映射",
                value = if (settings.customHosts.isEmpty()) "未配置" else "${settings.customHosts.size} 条",
                onClick = {
                    sheets.open(SheetSpec("settings-hosts") { ctl ->
                        LocalHostsSheet(graph = graph, settings = settings, controller = ctl)
                    })
                },
            )
            InsetDivider(16.dp)
            WispRow(
                title = "切网恢复",
                value = if (state.phase == com.wisp.app.service.ConnPhase.CONNECTED) state.recovery.settingsSummary else "自动",
                onClick = {
                    sheets.open(SheetSpec("settings-recovery") { ctl -> RecoveryStatusSheet(graph, ctl) })
                },
            )
            InsetDivider(16.dp)
            WispRow(
                title = "后台运行",
                onClick = {
                    sheets.open(SheetSpec("settings-background") { ctl -> BackgroundSheet(controller = ctl) })
                },
            )
            InsetDivider(16.dp)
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

/** TUN stack, MTU and IPv6 kernel tuning sheet (v2.0.0). */
@Composable
private fun EngineTuningSheet(
    graph: com.wisp.app.AppGraph,
    settings: AppSettings,
    controller: SheetController,
) {
    val c = LocalWispColors.current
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

    SheetHeader(title = "内核与 TUN", controller = controller)
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
        Text("TUN 协议栈", style = WispType.label, color = c.mid)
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
            placeholder = "1280–9000，默认 1500",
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
            title = "IPv6 流量支持",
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
            text = if (connected) "保存并重载" else "保存",
            busy = saving,
            onClick = {
                if (mtuVal == null || mtuVal !in 1280..9000) {
                    error = "MTU 需在 1280 到 9000 之间"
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
        Spacer(Modifier.height(12.dp))
        WispTextField(
            value = dnsDirect,
            onValueChange = { dnsDirect = it; fieldError = null },
            label = "直连 DNS",
            placeholder = "留空跟随配置，如 223.5.5.5、https:// 或 tls://",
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
            label = "远程 DoH",
            placeholder = "留空跟随配置，如 https://dns.google/dns-query",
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
                    RowAction("清除", onClick = {
                        if (direct) dnsDirect = "" else dnsRemote = ""
                        fieldError = null
                    })
                }
            }
        }
        if (applied != null && connected) {
            Spacer(Modifier.height(10.dp))
            Text(
                "Fake-IP ${if (applied.fakeIp) "开" else "关"}  ${applied.directDns}  ${com.wisp.app.data.hostOfUrl(applied.remoteDoh) ?: "默认"}",
                style = WispType.caption,
                color = c.mid,
            )
        }
    }
    val changed = dnsDirect.trim() != settings.dnsDirect.orEmpty() ||
        dnsRemote.trim() != settings.dnsRemote.orEmpty() || fakeIp != settings.fakeIpOverride
    if (changed) PrimaryButton(
        text = if (connected) "保存并重载" else "保存",
        busy = saving,
        onClick = {
            val direct = dnsDirect.trim()
            val remote = dnsRemote.trim()
            if (direct.isNotEmpty() && !NetUtil.isValidDirectDns(direct)) {
                fieldError = "直连 DNS 需为 IPv4、DoH (https://) 或 DoT (tls://) 地址"
                errorIsDirect = true
                return@PrimaryButton
            }
            if (remote.isNotEmpty() && !NetUtil.isValidHttpsUrl(remote)) {
                fieldError = "远程 DoH 需为 HTTPS 地址（不含账号与参数）"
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

    SheetHeader(
        title = "局域网共享",
        controller = controller,
    )
    SheetPanel {
        ToggleRow(
            title = "允许局域网接入",
            subtitle = if (connected && state.activeSceneLanOverride != null) {
                "全局默认  当前场景${if (sharing) "已开启" else "已关闭"}共享"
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
        label = "混合代理端口",
        placeholder = "默认 7890，范围 1024–65535",
    )
    portError?.let { msg ->
        Text(msg, style = WispType.caption, color = c.warn, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
    }

    if (applied != null && sharing) {
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            val portNum = applied.mixedPort
            if (lanIps.isEmpty()) {
                WispEmptyRow("当前未检测到 Wi-Fi 或热点局域网地址")
            } else {
                lanIps.take(3).forEachIndexed { idx, ip ->
                    if (idx > 0) InsetDivider(16.dp)
                    val addr = "$ip:$portNum"
                    SheetRow(
                        title = addr,
                        subtitle = "点击复制并在其他设备填入 HTTP 或 SOCKS5 代理",
                        value = "复制",
                        valueColor = c.accent,
                        onClick = {
                            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Wisp LAN Proxy", addr))
                            Toast.makeText(context, "已复制 $addr", Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }
        }
    }

    val changed = enabled != settings.allowLan || portText.toIntOrNull() != settings.mixedPort
    if (changed) {
        PrimaryButton(
            text = if (connected) "保存并重载" else "保存",
            busy = saving,
            onClick = {
                val p = portText.toIntOrNull()
                if (p == null || p !in 1024..65535) {
                    portError = "端口号需在 1024 到 65535 之间"
                    return@PrimaryButton
                }
                if (!LocalNetworkOptions.validPort(p)) {
                    portError = "该端口由内核测速占用，请更换端口"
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

    SheetHeader(
        title = "本地 Host 映射",
        controller = controller,
    )
    WispTextField(
        value = domain,
        onValueChange = { domain = it; error = null },
        label = "域名",
        placeholder = "nas.home",
    )
    Spacer(Modifier.height(10.dp))
    WispTextField(
        value = ip,
        onValueChange = { ip = it; error = null },
        label = "目标 IP",
        placeholder = "192.168.1.10",
    )
    error?.let { msg ->
        Text(msg, style = WispType.caption, color = c.warn, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
    }
    PrimaryButton(
        text = if (connected) "添加并重载" else "添加映射",
        enabled = domain.isNotBlank() && ip.isNotBlank(),
        busy = saving,
        onClick = {
            val d = LocalNetworkOptions.host(domain)
            val targetIp = LocalNetworkOptions.address(ip)
            if (d == null) {
                error = "请输入有效域名"
                return@PrimaryButton
            }
            if (targetIp == null) {
                error = "请输入有效的 IPv4 或 IPv6 地址"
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
            WispEmptyRow("尚未添加本地 Host 映射")
        } else {
            hosts.entries.sortedBy { it.key }.forEachIndexed { idx, (h, v) ->
                if (idx > 0) InsetDivider(16.dp)
                SheetRow(
                    title = h,
                    subtitle = v,
                    value = "删除",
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
        InsetDivider(16.dp)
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
            if (index > 0) InsetDivider(16.dp)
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
            if (i > 0) InsetDivider(16.dp)
            SheetRow(
                title = title, checked = mode == item,
                value = if (needsApps && mode == item) "已选 ${selectedSet.size}" else null,
                onClick = { mode = item; query = "" },
            )
        }
    }
    if (needsApps) SheetPanel(modifier = Modifier.padding(top = 12.dp)) {
        Column(Modifier.padding(top = 12.dp)) {
            WispSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索应用名或包名",
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(6.dp))
            if (loading) {
                WispLoadingRow("加载已安装应用…")
            } else if (shown.isEmpty()) {
                WispEmptyRow("没有匹配的应用")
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
                                    Icon(WispIcons.Check, contentDescription = "已选择", tint = c.onAccent, modifier = Modifier.size(13.dp))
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
    if (!valid) SheetHint("至少选择一个应用")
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
