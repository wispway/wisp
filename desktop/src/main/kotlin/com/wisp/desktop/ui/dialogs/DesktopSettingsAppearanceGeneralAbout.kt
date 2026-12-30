package com.wisp.desktop.ui.dialogs

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProbeSpec
import com.wisp.core.compile.ProxyMode
import com.wisp.core.parse.NodeRenameRule
import com.wisp.core.util.NetUtil
import com.wisp.desktop.data.windowsProcessName
import com.wisp.desktop.runtime.DesktopPolicyUpdateResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.wisp.desktop.cloud.DesktopAuthConfig
import com.wisp.desktop.cloud.DesktopAuthProvider
import com.wisp.desktop.cloud.DesktopCloudResult
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.cloud.DesktopSnapshotItem
import com.wisp.desktop.data.DesktopAccountState
import com.wisp.desktop.data.DesktopProfileOverride
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.DesktopSyncStatus
import com.wisp.desktop.data.TrayStyle
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopNetworkInfo
import com.wisp.desktop.runtime.DesktopNetworkSceneMonitor
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.DesktopUpdateInfo
import com.wisp.desktop.runtime.HotkeySpec
import com.wisp.desktop.runtime.WindowsStartupManager
import com.wisp.desktop.ui.components.CraftedAuthButton
import com.wisp.desktop.ui.components.CraftedAuthField
import com.wisp.desktop.ui.components.DesktopAccountAvatar
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.GitHubBrandVector
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.OAuthProviderIcon
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.ThirdPartyProviderSlot
import com.wisp.desktop.ui.components.WispBrandMark
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.LocalDesktopStrings
import com.wisp.desktop.ui.theme.WispDesktopType
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import com.wisp.core.parse.ProfileParser
import com.wisp.desktop.data.DesktopHttp
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch


@Composable
internal fun SettingsAppearanceSection(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    scope: CoroutineScope,
    drafts: SettingsDrafts,
    applySettings: ((DesktopSettings) -> DesktopSettings) -> Unit,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    var accentExpanded by drafts.accentExpanded
    val swatches = remember {
        mapOf(
            DesktopSettings.ACCENT_BLUE to Color(0xFF0066FF),
            DesktopSettings.ACCENT_CYAN to Color(0xFF0891B2),
            DesktopSettings.ACCENT_SLATE to Color(0xFF334155),
            DesktopSettings.ACCENT_AMBER to Color(0xFFD97706),
        )
    }
    val currentAccentLabel = s.accentLabel(settings.accentTheme)
    val currentAccentDot = swatches[settings.accentTheme] ?: c.accent
    val accentChevRot by animateFloatAsState(
        targetValue = if (accentExpanded) 180f else 0f,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
    )

    SettingsGroupPanel(title = s.tr("工作台模式", "Workspace Mode")) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(s.tr("界面层级", "Experience Mode"), style = WispDesktopType.bodyMedium, color = c.ink)
                Text(
                    if (settings.expertMode) {
                        s.tr("已展开策略组、跨订阅链式代理、组合规则、编译配置与内核参数", "Full workbench: chains, composite rules, compiled JSON & kernel knobs")
                    } else {
                        s.tr("保持日常极简视图；随时可一键切至专家工作台", "Clean everyday view; switch to Expert anytime")
                    },
                    style = WispDesktopType.small,
                    color = c.quiet,
                )
            }
            SlidingSegmentedControl(
                items = listOf(false to s.tr("标准", "Standard"), true to s.tr("专家", "Expert")),
                selected = settings.expertMode,
                onSelect = { on ->
                    if (on != settings.expertMode) {
                        val result = graph.changeExpertMode(on)
                        scope.launch {
                            if (result.await() == null) {
                                toast.error(s.tr("未能切换专家模式", "Failed to switch mode"))
                            }
                        }
                    }
                },
            )
        }
    }

    SettingsGroupPanel(title = s.appearance) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.themeMode, style = WispDesktopType.bodyMedium, color = c.ink)
            SlidingSegmentedControl(
                items = listOf(null to s.themeSystem, false to s.themeLight, true to s.themeDark),
                selected = settings.darkTheme,
                onSelect = { mode ->
                    scope.launch {
                        if (!graph.settingsStore.update { it.copy(darkTheme = mode) }) {
                            toast.error(s.tr("未能切换主题模式", "Failed to change theme"))
                        }
                    }
                },
            )
        }

        SettingsInsetDivider()

        // Compact single-row Accent selector; clicks to gently expand the 4-swatch strip
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(s.accentColor, style = WispDesktopType.bodyMedium, color = c.ink)
                val triggerHover = remember { MutableInteractionSource() }
                val triggerHovered by triggerHover.collectIsHoveredAsState()
                val triggerShape = RoundedCornerShape(9.dp)
                Row(
                    modifier = Modifier
                        .clip(triggerShape)
                        .background(if (triggerHovered || accentExpanded) c.rowHover else c.surfaceSubtle)
                        .border(0.75.dp, c.surfaceBorder, triggerShape)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .hoverable(triggerHover)
                        .clickable(interactionSource = triggerHover, indication = null) {
                            accentExpanded = !accentExpanded
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(currentAccentDot),
                    )
                    Text(currentAccentLabel, style = WispDesktopType.caption.copy(fontWeight = FontWeight.Medium), color = c.ink)
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = s.accentColor,
                        tint = c.mid,
                        modifier = Modifier.size(15.dp).rotate(accentChevRot),
                    )
                }
            }

            AnimatedVisibility(
                visible = accentExpanded,
                enter = expandVertically(tween(180, easing = FastOutSlowInEasing)) + fadeIn(tween(150)),
                exit = shrinkVertically(tween(150, easing = FastOutSlowInEasing)) + fadeOut(tween(120)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.surfaceSubtle)
                        .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(10.dp))
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DesktopSettings.ACCENT_THEMES.forEach { (key, _) ->
                        val active = settings.accentTheme == key
                        val dotColor = swatches[key] ?: c.accent
                        val swHover = remember(key) { MutableInteractionSource() }
                        val swHovered by swHover.collectIsHoveredAsState()
                        val chipShape = RoundedCornerShape(8.dp)
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(chipShape)
                                .background(if (active) c.surface else if (swHovered) c.rowHover else Color.Transparent)
                                .then(if (active) Modifier.border(0.85.dp, c.accent.copy(alpha = 0.55f), chipShape) else Modifier)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .hoverable(swHover)
                                .clickable(interactionSource = swHover, indication = null) {
                                    accentExpanded = false
                                    if (!active) {
                                        scope.launch {
                                            if (!graph.settingsStore.update { it.copy(accentTheme = key) }) {
                                                toast.error(s.tr("未能切换强调色", "Failed to change accent color"))
                                            }
                                        }
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(dotColor),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (active) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(8.dp))
                                }
                            }
                            Text(
                                text = s.accentLabel(key),
                                style = if (active) WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold) else WispDesktopType.small,
                                color = if (active) c.ink else c.mid,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }

    SettingsGroupPanel(title = s.languageLabel) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.languageLabel, style = WispDesktopType.bodyMedium, color = c.ink)
            SlidingSegmentedControl(
                items = listOf(
                    DesktopSettings.LANG_SYSTEM to s.languageSystem,
                    DesktopSettings.LANG_ZH to s.languageZh,
                    DesktopSettings.LANG_EN to s.languageEn,
                ),
                selected = settings.language,
                onSelect = { lang ->
                    scope.launch {
                        if (!graph.settingsStore.update { it.copy(language = lang) }) {
                            toast.error("未能切换语言")
                        }
                    }
                },
            )
        }
    }

    SettingsGroupPanel(title = s.systemAndTray) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.trayStyle, style = WispDesktopType.bodyMedium, color = c.ink)
            SlidingSegmentedControl(
                items = listOf(TrayStyle.PANEL to s.trayPanel, TrayStyle.MENU to s.trayMenu),
                selected = settings.trayStyle,
                onSelect = { style ->
                    scope.launch {
                        if (!graph.settingsStore.update { it.copy(trayStyle = style) }) {
                            toast.error(s.tr("未能切换托盘样式", "Failed to change tray style"))
                        }
                    }
                },
            )
        }
        SettingsInsetDivider()
        SettingSwitchRow(s.minimizeToTray, settings.minimizeToTray) { on ->
            scope.launch {
                if (!graph.settingsStore.update { it.copy(minimizeToTray = on) }) {
                    toast.error(s.tr("未能保存托盘偏好", "Failed to save tray preference"))
                }
            }
        }
    }
}

@Composable
internal fun SettingsGeneralSection(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    scope: CoroutineScope,
    drafts: SettingsDrafts,
    applySettings: ((DesktopSettings) -> DesktopSettings) -> Unit,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    val clipboard = LocalClipboardManager.current
    var shellKind by drafts.shellKind
    var backupMode by drafts.backupMode
    var backupPassphrase by drafts.backupPassphrase
    var backupBusy by drafts.backupBusy
    var bootBusy by drafts.bootBusy
    var hkProxy by drafts.hkProxy
    var hkMode by drafts.hkMode
    var hkWindow by drafts.hkWindow
    SettingsGroupPanel(title = s.tr("启动与订阅", "Startup & Subscriptions")) {
        SettingSwitchRow(s.startOnBoot, settings.startOnBoot) { on ->
            if (bootBusy) return@SettingSwitchRow
            bootBusy = true
            val update = graph.scope.async { WindowsStartupManager.setEnabled(on, graph.settingsStore) }
            scope.launch {
                update.await().onSuccess {
                    toast.success(
                        if (on) s.tr("已开启开机自启", "Launch at login enabled")
                        else s.tr("已关闭开机自启", "Launch at login disabled"),
                    )
                }.onFailure {
                    toast.warning(it.message ?: s.tr("暂时无法修改开机自启", "Failed to change startup setting"))
                }
                bootBusy = false
            }
        }
        SettingsInsetDivider()
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.autoUpdateSub, style = WispDesktopType.bodyMedium, color = c.ink)
            SlidingSegmentedControl(
                items = listOf(0 to s.autoUpdateOff, 6 to "6h", 12 to "12h", 24 to "24h"),
                selected = settings.autoRefreshHours,
                onSelect = { hours ->
                    scope.launch {
                        if (!graph.settingsStore.update { it.copy(autoRefreshHours = hours) }) {
                            toast.error(s.tr("未能保存更新周期", "Failed to save refresh interval"))
                        }
                    }
                },
            )
        }
    }

    SettingsGroupPanel(title = s.tr("代理行为", "Proxy Behavior")) {
        SettingSwitchRow(s.lanShare, settings.allowLan) { on ->
            applySettings { it.copy(allowLan = on) }
        }
        SettingsInsetDivider()
        SettingSwitchRow(s.fakeIp, settings.fakeIp) { on ->
            applySettings { it.copy(fakeIp = on) }
        }
    }

    SettingsGroupPanel(title = s.terminalProxyCmd) {
        val proxyCmd = remember(shellKind, settings.mixedPort) {
            settings.mixedPort.takeIf(LocalNetworkOptions::validPort)?.let {
                DesktopFormat.terminalProxyCommand(shellKind, it)
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SlidingSegmentedControl(
                items = listOf("powershell" to "PowerShell", "cmd" to "CMD", "bash" to "Bash"),
                selected = shellKind,
                onSelect = { shellKind = it },
            )
            DesktopButton(
                text = "复制命令",
                enabled = proxyCmd != null,
                accentSoft = true,
                leading = { Icon(Icons.Outlined.ContentCopy, contentDescription = null, tint = c.accent, modifier = Modifier.size(13.5.dp)) },
                onClick = {
                    if (proxyCmd == null) return@DesktopButton
                    try {
                        clipboard.setText(AnnotatedString(proxyCmd))
                        toast.success("已复制终端代理命令")
                    } catch (_: IllegalStateException) {
                        toast.warning("剪贴板暂不可用，请稍后重试")
                    }
                },
            )
        }
        Text(
            text = proxyCmd ?: "本地端口无效，请先在网络设置中修改",
            style = WispDesktopType.mono.copy(fontSize = 11.5.sp),
            color = c.mid,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(c.surfaceSubtle)
                .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(9.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }

    SettingsGroupPanel(title = s.tr("启动与快捷键", "Launch & Hotkeys")) {
        SettingSwitchRow(s.tr("启动时自动连接代理", "Auto-connect on launch"), settings.autoConnectOnLaunch) { on ->
            scope.launch {
                if (!graph.settingsStore.update { it.copy(autoConnectOnLaunch = on) }) {
                    toast.error(s.tr("未能保存自动连接偏好", "Failed to save preference"))
                }
            }
        }
        SettingsInsetDivider()
        SettingSwitchRow(s.tr("启用全局快捷键", "Enable global hotkeys"), settings.hotkeysEnabled) { on ->
            scope.launch {
                if (!graph.settingsStore.update { it.copy(hotkeysEnabled = on) }) {
                    toast.error(s.tr("未能保存快捷键开关", "Failed to save hotkey preference"))
                }
            }
        }
        if (settings.hotkeysEnabled) {
            SettingsInsetDivider()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DesktopTextField(hkProxy, { hkProxy = it }, "启停（Ctrl+Alt+P）", modifier = Modifier.weight(1f))
                DesktopTextField(hkMode, { hkMode = it }, "模式（Ctrl+Alt+M）", modifier = Modifier.weight(1f))
                DesktopTextField(hkWindow, { hkWindow = it }, "主窗（Ctrl+Alt+W）", modifier = Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DesktopButton("保存快捷键", accentSoft = true) {
                    val p1 = HotkeySpec.parse(hkProxy)?.normalized
                    val p2 = HotkeySpec.parse(hkMode)?.normalized
                    val p3 = HotkeySpec.parse(hkWindow)?.normalized
                    if (p1 == null || p2 == null || p3 == null) {
                        toast.warning("格式需含修饰键，如 Ctrl+Alt+P")
                        return@DesktopButton
                    }
                    if (setOf(p1, p2, p3).size < 3) {
                        toast.warning("快捷键不能重复")
                        return@DesktopButton
                    }
                    scope.launch {
                        if (graph.settingsStore.update {
                                it.copy(hotkeyToggleProxy = p1, hotkeyCycleMode = p2, hotkeyToggleWindow = p3)
                            }
                        ) {
                            toast.success("全局快捷键已更新")
                        } else {
                            toast.error("保存快捷键失败")
                        }
                    }
                }
            }
        }
    }
    SettingsGroupPanel(title = s.offlineBackup) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DesktopButton(
                text = s.exportBackup,
                accentSoft = backupMode == "export",
                enabled = !backupBusy,
                modifier = Modifier.weight(1f),
                onClick = {
                    backupPassphrase = ""
                    backupMode = if (backupMode == "export") null else "export"
                },
            )
            DesktopButton(
                text = s.importBackup,
                accentSoft = backupMode == "import",
                enabled = !backupBusy,
                modifier = Modifier.weight(1f),
                onClick = {
                    backupPassphrase = ""
                    backupMode = if (backupMode == "import") null else "import"
                },
            )
        }
        AnimatedVisibility(visible = backupMode != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DesktopTextField(
                    value = backupPassphrase,
                    onValueChange = { backupPassphrase = it },
                    placeholder = s.backupPassphraseHint,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    DesktopButton(s.cancel, enabled = !backupBusy) {
                        backupMode = null
                        backupPassphrase = ""
                    }
                    DesktopButton(
                        text = if (backupBusy) "处理中…" else s.confirm,
                        primary = true,
                        enabled = !backupBusy && backupPassphrase.length >= 6,
                        onClick = {
                            if (backupBusy) return@DesktopButton
                            val mode = backupMode ?: return@DesktopButton
                            val pass = backupPassphrase
                            val chosen = pickWispBackupFile(isSave = mode == "export")
                            if (chosen == null) return@DesktopButton
                            val target = if (mode == "export") backupDestination(chosen) { file ->
                                val prompt = if (s.isEnglish) "Replace ${file.name}?" else "覆盖 ${file.name}？"
                                javax.swing.JOptionPane.showConfirmDialog(
                                    null, prompt, s.exportBackup, javax.swing.JOptionPane.YES_NO_OPTION,
                                ) == javax.swing.JOptionPane.YES_OPTION
                            } ?: return@DesktopButton else chosen
                            backupBusy = true
                            scope.launch {
                                if (mode == "export") {
                                    graph.exportOfflineBackup(target, pass)
                                        .onSuccess {
                                            toast.success("加密备份已导出")
                                            backupMode = null
                                            backupPassphrase = ""
                                        }
                                        .onFailure { toast.error(it.message ?: "导出备份失败") }
                                } else {
                                    graph.importOfflineBackup(chosen, pass)
                                        .onSuccess { count ->
                                            toast.success(if (count > 0) "已恢复规则与 $count 个配置" else "已恢复规则配置")
                                            backupMode = null
                                            backupPassphrase = ""
                                        }
                                        .onFailure { toast.error(it.message ?: "恢复备份失败") }
                                }
                                backupBusy = false
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsAboutSection(
    graph: DesktopAppGraph,
    runtime: DesktopRuntimeState,
    availableUpdate: DesktopUpdateInfo?,
    checkingUpdate: Boolean,
    download: InstallerDownload,
    onCheckUpdate: () -> Unit,
    onQuitForUpdate: () -> Unit,
    openExternalUrl: (String) -> Unit,
    scope: CoroutineScope,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    // Single unified Brand + Update card (zero redundant second card, progress bar embedded inside)
    val found = availableUpdate
    val prog = download.progress
    SettingsGroupPanel {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            WispBrandMark(size = 46.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Text("Wisp", style = WispDesktopType.heading, color = c.ink)
                    Text(
                        text = "v${DesktopUpdateChecker.CURRENT_VERSION}",
                        style = WispDesktopType.monoStrong.copy(fontSize = 11.sp),
                        color = c.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(c.accentSoft)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    if (found != null) {
                        Text(
                            text = "→ v${found.versionName}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = WispDesktopType.monoStrong.copy(fontSize = 11.sp),
                            color = c.success,
                        )
                    }
                }
                Text(s.brandTagline, style = WispDesktopType.caption, color = c.mid)
            }
            val updateBtnText = when {
                prog != null && prog < 0f -> s.downloading
                prog != null -> "${s.downloading} ${(prog * 100).toInt()}%"
                checkingUpdate -> s.checkingUpdate
                found != null && !DesktopUpdateChecker.canInstall(found) -> s.openDownloadPage
                found != null -> s.updateNow
                else -> s.checkUpdate
            }
            DesktopButton(
                text = updateBtnText,
                primary = found != null,
                accentSoft = found == null,
                enabled = !checkingUpdate && prog == null,
                onClick = {
                    if (found == null) {
                        onCheckUpdate()
                    } else if (!DesktopUpdateChecker.canInstall(found)) {
                        openExternalUrl(found.downloadUrl)
                    } else {
                        download.start(fetch = { report ->
                            DesktopUpdateChecker.downloadAndVerifyInstaller(
                                info = found,
                                targetDir = File(graph.paths.rootDir, "updates"),
                                localMixedPort = graph.controller.runningMixedPort(),
                                onProgress = report,
                            )
                        }) { result ->
                            result.onSuccess { installer ->
                                val isExe = installer.name.endsWith(".exe", ignoreCase = true)
                                DesktopUpdateChecker.launchInstaller(installer, silent = isExe)
                                    .onSuccess {
                                        if (isExe) {
                                            toast.success("正在安装更新并自动重启…")
                                            onQuitForUpdate()
                                        } else {
                                            toast.success("校验通过，正在启动安装程序")
                                        }
                                    }
                                    .onFailure { toast.warning(it.message ?: "无法启动安装程序") }
                            }.onFailure { err ->
                                toast.error(err.message ?: "下载安装包失败")
                            }
                        }
                    }
                },
            )
        }

        AnimatedVisibility(visible = prog != null) {
            if (prog != null) {
                Box(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    if (prog < 0f) {
                        androidx.compose.material3.LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(3.5.dp).clip(CircleShape),
                            color = c.accent,
                            trackColor = c.track,
                        )
                    } else {
                        androidx.compose.material3.LinearProgressIndicator(
                            progress = { prog.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(3.5.dp).clip(CircleShape),
                            color = c.accent,
                            trackColor = c.track,
                        )
                    }
                }
            }
        }
    }

    SettingsGroupPanel(title = s.sectionResources) {
        AboutLinkRow(
            icon = GitHubBrandVector,
            title = s.githubRepo,
            onClick = { openExternalUrl("https://github.com/wispway/wisp") },
        )
        SettingsInsetDivider()
        AboutLinkRow(
            icon = Icons.Outlined.NewReleases,
            title = s.releaseNotes,
            onClick = { openExternalUrl("https://github.com/wispway/wisp/releases") },
        )
        SettingsInsetDivider()
        AboutLinkRow(
            icon = Icons.Outlined.BugReport,
            title = s.feedbackIssue,
            onClick = { openExternalUrl("https://github.com/wispway/wisp/issues") },
        )
        SettingsInsetDivider()
        AboutLinkRow(
            icon = Icons.Outlined.FolderOpen,
            title = s.openDataDir,
            onClick = {
                runCatching {
                    graph.paths.rootDir.mkdirs()
                    if (Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().open(graph.paths.rootDir)
                    } else error("unsupported")
                }.onFailure { toast.warning("未能打开数据目录") }
            },
        )
        SettingsInsetDivider()
        AboutLinkRow(
            icon = Icons.Outlined.BugReport,
            title = "导出脱敏诊断包（.zip）",
            onClick = {
                scope.launch {
                    val chosen = withContext(Dispatchers.IO) {
                        val dialog = FileDialog(null as Frame?, "导出脱敏诊断包", FileDialog.SAVE)
                        dialog.file = "wisp-diagnostics.zip"
                        try {
                            dialog.isVisible = true
                            dialog.files.firstOrNull()
                        } finally {
                            dialog.dispose()
                        }
                    } ?: return@launch
                    val target = backupDestination(chosen, ".zip") { file ->
                        javax.swing.JOptionPane.showConfirmDialog(
                            null, "覆盖 ${file.name}？", "导出脱敏诊断包", javax.swing.JOptionPane.YES_NO_OPTION,
                        ) == javax.swing.JOptionPane.YES_OPTION
                    } ?: return@launch
                    graph.exportSanitizedDiagnostics(target)
                        .onSuccess { toast.success("已导出脱敏诊断包") }
                        .onFailure { toast.error(it.message ?: "导出诊断包失败") }
                }
            },
        )
    }

    SettingsGroupPanel(title = s.sectionRuntime) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(s.proxyCore, style = WispDesktopType.caption, color = c.mid)
            Text("sing-box ${runtime.singBoxVersion}", style = WispDesktopType.monoStrong, color = c.ink)
        }
        SettingsInsetDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(s.systemArch, style = WispDesktopType.caption, color = c.mid)
            Text("Windows ${System.getProperty("os.arch").orEmpty()}", style = WispDesktopType.mono, color = c.mid)
        }
    }
}
