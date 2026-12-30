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
import androidx.compose.runtime.MutableState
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


internal class InstallerDownload(private val scope: CoroutineScope) {
    var progress by mutableStateOf<Float?>(null)
        private set

    fun start(fetch: suspend ((Float) -> Unit) -> Result<File>, complete: (Result<File>) -> Unit) {
        // Two clicks can arrive before the disabled button is recomposed.
        if (progress != null) return
        progress = -1f
        scope.launch {
            try {
                val result = fetch { progress = it }
                ensureActive()
                complete(result)
            } finally {
                progress = null
            }
        }
    }
}

// Keep the download across tab changes, not across a new release source or dialog exit.
@Composable
internal fun rememberInstallerDownload(update: DesktopUpdateInfo?, exiting: Boolean) = key(update, exiting) {
    val scope = rememberCoroutineScope()
    remember { InstallerDownload(scope) }
}

internal enum class SettingsSection(val title: String, val icon: ImageVector) {
    APPEARANCE("外观与主题", Icons.Outlined.Palette),
    GENERAL("运行与常规", Icons.Outlined.Tune),
    NETWORK("网络与内核", Icons.Outlined.Memory),
    ABOUT("关于与更新", Icons.Outlined.Info),
}

@Composable
fun SettingsDialog(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    runtime: DesktopRuntimeState,
    availableUpdate: DesktopUpdateInfo?,
    checkingUpdate: Boolean,
    onCheckUpdate: () -> Unit,
    onQuitForUpdate: () -> Unit = {},
    visibilityScope: AnimatedVisibilityScope? = null,
    onDismiss: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val shape = RoundedCornerShape(18.dp)

    var section by remember { mutableStateOf(SettingsSection.APPEARANCE) }
    val exiting = visibilityScope != null && visibilityScope.transition.targetState != EnterExitState.Visible
    val inputGuard = if (exiting) {
        val focus = LocalFocusManager.current
        LaunchedEffect(Unit) { focus.clearFocus(force = true) }
        Modifier.onPreviewKeyEvent { true }.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    } else Modifier

    val cardAnimModifier = if (visibilityScope != null) {
        with(visibilityScope) {
            Modifier.animateEnterExit(
                enter = scaleIn(
                    initialScale = 0.95f,
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                ) + slideInVertically(
                    initialOffsetY = { (it * 0.04f).toInt() },
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                ),
                exit = scaleOut(
                    targetScale = 0.97f,
                    animationSpec = tween(140, easing = FastOutSlowInEasing),
                ),
            )
        }
    } else Modifier

    val download = rememberInstallerDownload(availableUpdate, exiting)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.modalScrim)
            .then(inputGuard)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = cardAnimModifier
                .width(676.dp)
                .height(544.dp)
                .shadow(
                    elevation = 22.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = if (c.dark) 0.56f else 0.18f),
                    spotColor = Color.Black.copy(alpha = if (c.dark) 0.56f else 0.18f),
                )
                .clip(shape)
                .background(c.canvas)
                .border(1.dp, c.surfaceBorder, shape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            // Left tactile settings sidebar
            Column(
                modifier = Modifier
                    .width(168.dp)
                    .fillMaxHeight()
                    .background(c.shell)
                    .padding(horizontal = 12.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = s.settingsTitle,
                    style = WispDesktopType.heading,
                    color = c.ink,
                    modifier = Modifier.padding(start = 8.dp, bottom = 12.dp),
                )
                SettingsSection.entries.forEach { item ->
                    val sel = item == section
                    val itemLabel = when (item) {
                        SettingsSection.APPEARANCE -> s.appearance
                        SettingsSection.GENERAL -> s.sectionGeneral
                        SettingsSection.NETWORK -> s.sectionNetwork
                        SettingsSection.ABOUT -> s.sectionAbout
                    }
                    val hover = remember(item) { MutableInteractionSource() }
                    val hovered by hover.collectIsHoveredAsState()
                    val navShape = RoundedCornerShape(10.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(navShape)
                            .background(if (sel) c.surface else if (hovered) c.rowHover else Color.Transparent)
                            .then(if (sel) Modifier.border(0.75.dp, c.surfaceBorder, navShape) else Modifier)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .hoverable(hover)
                            .clickable(interactionSource = hover, indication = null) { section = item }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = null,
                            tint = if (sel) c.accent else c.mid,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = itemLabel,
                            style = if (sel) WispDesktopType.bodyStrong else WispDesktopType.bodyMedium,
                            color = if (sel) c.ink else c.mid,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Right elevated settings detail pane
            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                val sectionTitle = when (section) {
                    SettingsSection.APPEARANCE -> s.appearance
                    SettingsSection.GENERAL -> s.sectionGeneral
                    SettingsSection.NETWORK -> s.sectionNetwork
                    SettingsSection.ABOUT -> s.sectionAbout
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 16.dp, top = 16.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(sectionTitle, style = WispDesktopType.topbar, color = c.ink)
                    val closeHover = remember { MutableInteractionSource() }
                    val hovered by closeHover.collectIsHoveredAsState()
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (hovered) c.rowHover else Color.Transparent)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .hoverable(closeHover)
                            .clickable(interactionSource = closeHover, indication = null, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = c.mid, modifier = Modifier.size(16.dp))
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    SettingsDetailBody(
                        graph = graph,
                        settings = settings,
                        runtime = runtime,
                        section = section,
                        availableUpdate = availableUpdate,
                        checkingUpdate = checkingUpdate,
                        download = download,
                        onCheckUpdate = onCheckUpdate,
                        onQuitForUpdate = onQuitForUpdate,
                        fullWidth = false,
                    )
                }
            }
        }
    }
}


// AnimatedContent disposes inactive sections. Keep their edits and in-flight guards
// in the same composition as the scope that runs the work, never in saved state.
internal class SettingsDrafts(
    val accentExpanded: MutableState<Boolean>,
    val shellKind: MutableState<String>,
    val backupMode: MutableState<String?>,
    val backupPassphrase: MutableState<String>,
    val backupBusy: MutableState<Boolean>,
    val bootBusy: MutableState<Boolean>,
    val hkProxy: MutableState<String>,
    val hkMode: MutableState<String>,
    val hkWindow: MutableState<String>,
    val saving: MutableState<Boolean>,
    val tunSvcBusy: MutableState<Boolean>,
    val portText: MutableState<String>,
    val directDns: MutableState<String>,
    val remoteDoh: MutableState<String>,
    val probeUrlText: MutableState<String>,
    val bypassText: MutableState<String>,
    val binPath: MutableState<String>,
    val sniffTimeoutText: MutableState<String>,
    val fakeIpRangeText: MutableState<String>,
    val newDnsDomain: MutableState<String>,
    val newDnsServer: MutableState<String>,
    val detectedNet: MutableState<DesktopNetworkInfo>,
    val newWifiSsid: MutableState<String>,
    val newWifiMode: MutableState<ProxyMode>,
    val draftAllow: MutableState<Boolean>,
    val newProcessName: MutableState<String>,
)

@Composable
internal fun rememberSettingsDrafts(settings: DesktopSettings): SettingsDrafts {
    val draftAllow = remember(settings.processProxyMode, settings.allowProcesses) { mutableStateOf(false) }
    val processMode = if (draftAllow.value) PerAppMode.ALLOW else settings.processProxyMode
    return SettingsDrafts(
        accentExpanded = remember { mutableStateOf(false) },
        shellKind = remember { mutableStateOf("powershell") },
        backupMode = remember { mutableStateOf<String?>(null) },
        backupPassphrase = remember { mutableStateOf("") },
        backupBusy = remember { mutableStateOf(false) },
        bootBusy = remember { mutableStateOf(false) },
        hkProxy = remember(settings.hotkeyToggleProxy) { mutableStateOf(settings.hotkeyToggleProxy) },
        hkMode = remember(settings.hotkeyCycleMode) { mutableStateOf(settings.hotkeyCycleMode) },
        hkWindow = remember(settings.hotkeyToggleWindow) { mutableStateOf(settings.hotkeyToggleWindow) },
        saving = remember { mutableStateOf(false) },
        tunSvcBusy = remember { mutableStateOf(false) },
        portText = remember(settings.mixedPort) { mutableStateOf(settings.mixedPort.toString()) },
        directDns = remember(settings.directDns) { mutableStateOf(settings.directDns) },
        remoteDoh = remember(settings.remoteDoh) { mutableStateOf(settings.remoteDoh) },
        probeUrlText = remember(settings.probeUrl) { mutableStateOf(settings.probeUrl) },
        bypassText = remember(settings.systemProxyBypass) { mutableStateOf(settings.systemProxyBypass) },
        binPath = remember(settings.singBoxPath) { mutableStateOf(settings.singBoxPath.orEmpty()) },
        sniffTimeoutText = remember(settings.sniffTimeoutMs) { mutableStateOf(settings.sniffTimeoutMs.toString()) },
        fakeIpRangeText = remember(settings.fakeIpInet4Range) { mutableStateOf(settings.fakeIpInet4Range) },
        newDnsDomain = remember { mutableStateOf("") },
        newDnsServer = remember { mutableStateOf("") },
        detectedNet = remember { mutableStateOf(DesktopNetworkInfo()) },
        newWifiSsid = remember { mutableStateOf("") },
        newWifiMode = remember { mutableStateOf(ProxyMode.DIRECT) },
        draftAllow = draftAllow,
        newProcessName = remember(processMode) { mutableStateOf("") },
    )
}

@Composable
internal fun SettingsDetailBody(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    runtime: DesktopRuntimeState,
    section: SettingsSection,
    availableUpdate: DesktopUpdateInfo?,
    checkingUpdate: Boolean,
    download: InstallerDownload,
    onCheckUpdate: () -> Unit,
    onQuitForUpdate: () -> Unit = {},
    fullWidth: Boolean = false,
) {
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()

    val drafts = rememberSettingsDrafts(settings)

    fun openExternalUrl(url: String) {
        runCatching {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI(url))
            } else {
                error("unsupported")
            }
        }.onFailure { toast.warning("未能打开系统浏览器") }
    }

    fun applySettings(edit: (DesktopSettings) -> DesktopSettings) {
        val result = graph.controller.saveAndReload { graph.settingsStore.update(edit) }
        scope.launch {
            if (!result.await()) toast.error("设置保存失败")
        }
    }

    AnimatedContent(
        targetState = section,
        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(100)) },
        label = "settings_section",
        modifier = Modifier.fillMaxSize(),
    ) { current ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = if (fullWidth) 4.dp else 24.dp,
                    end = if (fullWidth) 4.dp else 24.dp,
                    top = if (fullWidth) 2.dp else 6.dp,
                    bottom = 22.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (current) {
                SettingsSection.APPEARANCE -> SettingsAppearanceSection(graph, settings, scope, drafts, ::applySettings)
                SettingsSection.GENERAL -> SettingsGeneralSection(graph, settings, scope, drafts, ::applySettings)
                SettingsSection.NETWORK -> SettingsNetworkSection(graph, settings, runtime, scope, drafts, ::applySettings)
                SettingsSection.ABOUT -> SettingsAboutSection(
                    graph = graph,
                    runtime = runtime,
                    availableUpdate = availableUpdate,
                    checkingUpdate = checkingUpdate,
                    download = download,
                    onCheckUpdate = onCheckUpdate,
                    onQuitForUpdate = onQuitForUpdate,
                    openExternalUrl = ::openExternalUrl,
                    scope = scope,
                )
            }
        }
    }
}

@Composable
internal fun SettingsGroupPanel(
    title: String? = null,
    content: @Composable () -> Unit,
) {
    val c = LocalDesktopColors.current
    val shape = RoundedCornerShape(14.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                style = WispDesktopType.eyebrow.copy(fontSize = 12.sp),
                color = c.mid,
                modifier = Modifier.padding(start = 2.dp),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(c.surface)
                .border(0.85.dp, c.surfaceBorder, shape)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
        }
    }
}

@Composable
internal fun SettingsInsetDivider() {
    val c = LocalDesktopColors.current
    Box(Modifier.fillMaxWidth().height(0.8.dp).background(c.surfaceBorder))
}

// Native FileDialog confirms the exact path; Swing JFileChooser does not.
internal fun backupDestination(
    chosen: File,
    extension: String = ".wisp",
    exactPathConfirmed: Boolean = true,
    confirm: (File) -> Boolean,
): File? {
    val exact = chosen.name.endsWith(extension, ignoreCase = true)
    if (exact && exactPathConfirmed) return chosen
    val target = if (exact) chosen else File(chosen.parentFile, "${chosen.name}$extension")
    return target.takeIf { !it.exists() || confirm(it) }
}

internal fun pickWispBackupFile(isSave: Boolean): File? {
    val dialog = FileDialog(null as Frame?, if (isSave) "导出 Wisp 备份" else "选择 Wisp 备份文件", if (isSave) FileDialog.SAVE else FileDialog.LOAD)
    if (isSave) dialog.file = "wisp-backup.wisp"
    dialog.setFilenameFilter { _, name -> name.endsWith(".wisp", ignoreCase = true) }
    return try {
        dialog.isVisible = true
        dialog.files.firstOrNull()
    } finally {
        dialog.dispose()
    }
}

@Composable
internal fun AboutLinkRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val hover = remember(title) { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(if (hovered) c.rowHover else Color.Transparent)
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(hover)
            .clickable(interactionSource = hover, indication = null, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (hovered) c.accent else c.mid,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = title,
            style = WispDesktopType.bodyMedium,
            color = c.ink,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
            contentDescription = null,
            tint = c.quiet,
            modifier = Modifier.size(14.dp),
        )
    }
}

@Composable
internal fun SettingSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val c = LocalDesktopColors.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispDesktopType.bodyMedium, color = c.ink)
        WispDesktopSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
