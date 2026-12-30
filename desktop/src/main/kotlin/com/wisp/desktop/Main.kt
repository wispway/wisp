package com.wisp.desktop

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowDecoration
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowScope
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Node
import com.wisp.desktop.data.TrayStyle
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopHotkeyAction
import com.wisp.desktop.runtime.DesktopNetworkSceneMonitor
import com.wisp.desktop.runtime.DesktopRecoveryMonitor
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.DesktopUpdateInfo
import com.wisp.desktop.runtime.WindowsGlobalHotkeyManager
import com.wisp.desktop.runtime.WindowsPrivilege
import com.wisp.desktop.ui.TrayAnchor
import com.wisp.desktop.ui.TrayPopoverWindow
import com.wisp.desktop.ui.WindowsDwmStyler
import com.wisp.desktop.ui.WindowsTrayController
import com.wisp.desktop.ui.WispTrayIconRenderer
import com.wisp.desktop.ui.WispTrayMenuContent
import com.wisp.desktop.ui.WispTrayPanelContent
import com.wisp.desktop.ui.components.DesktopAccountAvatar
import com.wisp.desktop.ui.components.DesktopAvatarContext
import com.wisp.desktop.ui.components.DesktopCobaltPreloadStage
import com.wisp.desktop.ui.components.DesktopLaunchCurtain
import com.wisp.desktop.ui.components.DesktopToastController
import com.wisp.desktop.ui.components.DesktopToastHost
import com.wisp.desktop.ui.components.DesktopToastTimers
import com.wisp.desktop.ui.components.DesktopWelcomeOverlay
import com.wisp.desktop.ui.components.LocalDesktopAvatarContext
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.NodeShareDialog
import com.wisp.desktop.ui.components.WispBrandMark
import com.wisp.desktop.ui.components.resolveDesktopWelcomeKind
import com.wisp.desktop.ui.dialogs.AccountCloudDialog
import com.wisp.desktop.ui.dialogs.SettingsDialog
import com.wisp.desktop.ui.screens.ActivityScreen
import com.wisp.desktop.ui.screens.DiagnosticsScreen
import com.wisp.desktop.ui.screens.OverviewScreen
import com.wisp.desktop.ui.screens.ProfilesScreen
import com.wisp.desktop.ui.screens.ProxiesScreen
import com.wisp.desktop.ui.screens.RulesScreen
import com.wisp.desktop.ui.screens.SettingsScreen
import com.wisp.desktop.ui.screens.isSupportedProfileDropFile
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.LocalDesktopStrings
import com.wisp.desktop.ui.theme.WispDesktopTheme
import com.wisp.desktop.ui.theme.WispDesktopType
import com.wisp.desktop.ui.theme.desktopStringsFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.Insets
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.image.BufferedImage
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import javax.imageio.ImageIO

internal enum class DesktopTab(val title: String, val icon: ImageVector) {
    OVERVIEW("概览", Icons.Outlined.Home),
    PROXIES("代理", Icons.Outlined.Language),
    PROFILES("订阅", Icons.Outlined.Layers),
    RULES("分流", Icons.Outlined.Tune),
    ACTIVITY("活动", Icons.AutoMirrored.Outlined.ShowChart),
    DIAGNOSTICS("诊断", Icons.Outlined.Terminal),
}

// A quick-view target belongs only to the current visit and source profile.
internal class DesktopNavigation {
    var tab by mutableStateOf(DesktopTab.OVERVIEW)
        private set
    private var group by mutableStateOf<Pair<String?, String?>?>(null)

    fun select(next: DesktopTab) {
        if (next != tab) group = null
        tab = next
    }

    fun openProxies(profileId: String?, groupId: String?) {
        select(DesktopTab.PROXIES)
        group = profileId to groupId
    }

    fun initialGroup(profileId: String?): String? = group?.takeIf { it.first == profileId }?.second
}

// Authentication runs in the window scope across dialog disposal and session
// changes. A late success may dismiss its own opening, never a newer one.
internal class AccountDialogState {
    var visible by mutableStateOf(false)
        private set
    var opening by mutableStateOf(0L)
        private set

    fun open() {
        opening++
        visible = true
    }

    fun dismiss(owner: Long) {
        if (owner == opening) visible = false
    }
}

// Recovery, the proxy backup and the running config belong to a single desktop instance.
internal fun acquireInstance(root: Path, waitForHandoff: Boolean = false): FileChannel? {
    Files.createDirectories(root)
    val channel = FileChannel.open(root.resolve("desktop.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
    try {
        // ShellExecute can start the elevated child before the old process has restored the proxy.
        val retries = if (waitForHandoff) 150 else 0
        for (attempt in 0..retries) {
            try {
                if (channel.tryLock() != null) return channel
            } catch (_: OverlappingFileLockException) {
                // The same JVM already owns it.
            }
            if (attempt < retries) Thread.sleep(100)
        }
    } catch (ex: Exception) {
        channel.close()
        throw ex
    }
    channel.close()
    return null
}

internal class DesktopWindowLifecycle(initialVisible: Boolean = true) {
    var visible by mutableStateOf(initialVisible)
        private set
    var quitting by mutableStateOf(false)
        private set
    var restoreRequest by mutableStateOf(0)
        private set

    var settingsVisible by mutableStateOf(false)
    var welcomeDismissed by mutableStateOf(false)
        private set

    fun dismissWelcome(graph: DesktopAppGraph) {
        if (welcomeDismissed || quitting) return
        welcomeDismissed = true
        graph.markWelcomeSeen()
    }

    fun show() {
        if (quitting) return
        visible = true
        restoreRequest++
    }

    fun close(minimizeToTray: Boolean, trayInstalled: Boolean) {
        settingsVisible = false
        if (minimizeToTray && trayInstalled) visible = false else quit()
    }

    fun quit() {
        visible = false
        quitting = true
    }
}

internal class DesktopUpdates(
    val available: DesktopUpdateInfo?,
    val checking: Boolean,
    val refresh: () -> Unit,
)

// The window is disposed when hidden to tray. Keep one check and result per
// effective release source in the application, shared by the badge and About.
@Composable
internal fun rememberDesktopUpdates(
    lifecycle: DesktopWindowLifecycle,
    endpoint: String?,
    toast: DesktopToastController,
    fetch: suspend (String?) -> Result<DesktopUpdateInfo> = { DesktopUpdateChecker.checkLatest(it) },
): DesktopUpdates {
    var available by remember(endpoint) { mutableStateOf<DesktopUpdateInfo?>(null) }
    var checking by remember(endpoint) { mutableStateOf(true) }
    var request by remember(endpoint) { mutableIntStateOf(0) }
    LaunchedEffect(endpoint, request) {
        val manual = request != 0
        if (!manual) snapshotFlow { lifecycle.visible }.first { it }
        fetch(endpoint).onSuccess { info ->
            available = info.takeIf { it.isNewer }
            if (manual) toast.info(if (info.isNewer) "发现新版本 v${info.versionName}" else "当前已是最新版本")
        }.onFailure {
            if (manual) toast.warning("暂时无法连接更新服务")
        }
        checking = false
    }
    return DesktopUpdates(available, checking) {
        if (!checking) {
            checking = true
            request++
        }
    }
}

internal fun workArea(bounds: Rectangle, insets: Insets) = Rectangle(
    bounds.x + insets.left,
    bounds.y + insets.top,
    (bounds.width - insets.left - insets.right).coerceAtLeast(1),
    (bounds.height - insets.top - insets.bottom).coerceAtLeast(1),
)

internal fun initialWindowSize(area: Rectangle) = DpSize(minOf(1280, area.width).dp, minOf(810, area.height).dp)

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    val startMinimized = args.any { it.equals("--minimized", ignoreCase = true) }
    val enableTunOnStart = args.any { it.equals("--enable-tun", ignoreCase = true) }
    val graph = DesktopAppGraph()
    val elevatedHandoff = enableTunOnStart && WindowsPrivilege.isElevated()
    val instance = acquireInstance(graph.paths.rootDir.toPath(), waitForHandoff = elevatedHandoff) ?: return
    Runtime.getRuntime().addShutdownHook(Thread {
        instance.use { graph.shutdownBlocking() }
    })

    application {
        val initialSettings = remember { graph.settingsStore.peekInitial() }
        val expectWelcome = remember { initialSettings.lastSeenWelcomeVersion != DesktopUpdateChecker.CURRENT_VERSION }
        val lifecycle = remember { DesktopWindowLifecycle(initialVisible = !startMinimized) }
        var graphReady by remember { mutableStateOf(false) }
        var curtainVisible by remember { mutableStateOf(!startMinimized && !expectWelcome) }
        var initError by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(Unit) {
            val startedAt = System.nanoTime()
            val error = withContext(Dispatchers.IO) {
                try {
                    graph.initialize(elevatedHandoff)
                    null
                } catch (ex: java.io.IOException) {
                    ex.message ?: "初始化失败"
                }
            }
            if (lifecycle.quitting) return@LaunchedEffect
            if (error != null) {
                initError = error
                lifecycle.quit()
                return@LaunchedEffect
            }
            graphReady = true
            if (curtainVisible) {
                val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                val remaining = (220L - elapsedMs).coerceAtLeast(0L)
                if (remaining > 0L) delay(remaining)
                curtainVisible = false
            }
        }

        if (lifecycle.quitting) {
            LaunchedEffect(Unit) {
                try {
                    val err = initError
                    if (err != null) {
                        javax.swing.JOptionPane.showMessageDialog(null, err, "Wisp", javax.swing.JOptionPane.ERROR_MESSAGE)
                    }
                    graph.shutdown()
                } finally {
                    exitApplication()
                }
            }
            return@application
        }

        val initialArea = remember {
            val gc = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
            workArea(gc.bounds, Toolkit.getDefaultToolkit().getScreenInsets(gc))
        }
        val windowState = rememberWindowState(size = initialWindowSize(initialArea))
        val windowIconImage = remember { loadWispIcon("icons/wisp-256.png") }
        val trayIconImage = remember { WispTrayIconRenderer.iconFor(running = false, mode = initialSettings.mode, tunEnabled = false) }
        val windowIconPainter = remember(windowIconImage) { windowIconImage.toPainter() }
        val toastController = remember { DesktopToastController() }
        var trayPopoverAnchor by remember { mutableStateOf<TrayAnchor?>(null) }
        var trayPopoverClosedAt by remember { mutableStateOf<Long?>(null) }
        var trayInstalled by remember { mutableStateOf(false) }

        val showMain = {
            trayPopoverAnchor = null
            windowState.isMinimized = false
            lifecycle.show()
        }

        val requestClose = {
            trayPopoverAnchor = null
            if (!graphReady) {
                lifecycle.quit()
            } else {
                lifecycle.close(graph.settingsStore.current().minimizeToTray, trayInstalled)
            }
        }

        DesktopToastTimers(toastController)

        val updates = if (graphReady) {
            val account by graph.accountStore.state.collectAsState()
            rememberDesktopUpdates(
                lifecycle = lifecycle,
                endpoint = graph.cloudService.effectiveBaseUrl(account),
                toast = toastController,
                fetch = { ep ->
                    DesktopUpdateChecker.checkLatest(ep, localMixedPort = graph.controller.runningMixedPort())
                },
            )
        } else {
            DesktopUpdates(available = null, checking = false, refresh = {})
        }

        if (graphReady) {
            val settings by graph.settingsStore.state.collectAsState()
            val runtime by graph.controller.state.collectAsState()
            val account by graph.accountStore.state.collectAsState()

            // Auto-connect on launch when opted in
            LaunchedEffect(Unit) {
                if (graph.settingsStore.current().autoConnectOnLaunch &&
                    !graph.controller.state.value.isRunning &&
                    graph.profileStore.current().activeProfile != null
                ) {
                    graph.controller.setRunning(true)
                }
            }

            // Silent startup cloud pull when signed in and sync is enabled.
            LaunchedEffect(account.sessionEpoch) {
                val st = graph.accountStore.current()
                if (st.isSignedIn && st.session?.syncEnabled == true && graph.cloudService.effectiveBaseUrl(st) != null) {
                    kotlinx.coroutines.delay(1800L)
                    graph.cloudService.syncNow(expected = st, automatic = true)
                }
            }

            val trayController = remember {
                WindowsTrayController(
                    iconImage = trayIconImage,
                    onShowMainWindow = showMain,
                    onToggleTrayUi = { anchor ->
                        val now = System.nanoTime()
                        val closed = trayPopoverClosedAt
                        if (trayPopoverAnchor != null) {
                            trayPopoverAnchor = null
                            trayPopoverClosedAt = now
                        } else if (closed == null || now - closed > 180_000_000L) {
                            trayPopoverAnchor = anchor
                        }
                    },
                )
            }
            DisposableEffect(trayController) {
                trayController.install()
                trayInstalled = trayController.isInstalled
                if (startMinimized && !trayController.isInstalled) {
                    lifecycle.show()
                }
                onDispose {
                    trayInstalled = false
                    trayController.dispose()
                }
            }
            LaunchedEffect(runtime.isRunning, settings.mode, settings.tunEnabled, trayInstalled) {
                if (trayInstalled) {
                    trayController.updateVisualState(runtime.isRunning, settings.mode, settings.tunEnabled)
                }
            }
            LaunchedEffect(settings.autoRefreshHours) {
                val hours = settings.autoRefreshHours
                if (hours <= 0) return@LaunchedEffect
                val intervalMs = hours.coerceIn(1, 168) * 3_600_000L
                while (true) {
                    kotlinx.coroutines.delay(intervalMs)
                    graph.profileOperations.submitWhenIdle {
                        var refreshed = false
                        try {
                            for (meta in graph.profileStore.current().profiles) {
                                val src = meta.sourceUrl?.takeIf { it.isNotBlank() } ?: continue
                                val res = graph.profileStore.importFromUrl(src, meta.name, existingId = meta.id, activate = false)
                                if (res.isSuccess) refreshed = true
                            }
                        } finally {
                            if (refreshed) graph.controller.reloadIfRunning()
                        }
                    }
                }
            }

            LaunchedEffect(runtime.errorSequence) {
                val msg = runtime.lastError ?: return@LaunchedEffect
                if (msg.contains("连接代理后") || msg.startsWith("请先")) {
                    toastController.warning(msg)
                } else {
                    toastController.error(msg)
                }
            }

            LaunchedEffect(runtime.failoverSequence) {
                val msg = runtime.failoverNotice ?: return@LaunchedEffect
                if (runtime.failoverSequence > 0L && msg.isNotBlank()) {
                    toastController.info(msg)
                }
            }

            // Windows Native Global Hotkeys (zero-polling JNA RegisterHotKey)
            val hotkeyManager = remember {
                WindowsGlobalHotkeyManager { action ->
                    javax.swing.SwingUtilities.invokeLater {
                        when (action) {
                            DesktopHotkeyAction.TOGGLE_PROXY -> {
                                val rt = graph.controller.state.value
                                if (!rt.isBusy && graph.profileStore.current().activeProfile != null) {
                                    graph.controller.setRunning(!rt.isRunning)
                                }
                            }
                            DesktopHotkeyAction.CYCLE_MODE -> {
                                val next = when (graph.settingsStore.current().mode) {
                                    ProxyMode.RULE -> ProxyMode.GLOBAL
                                    ProxyMode.GLOBAL -> ProxyMode.DIRECT
                                    ProxyMode.DIRECT -> ProxyMode.RULE
                                }
                                graph.controller.setMode(next)
                                val label = when (next) {
                                    ProxyMode.RULE -> "智能分流"
                                    ProxyMode.GLOBAL -> "全局代理"
                                    ProxyMode.DIRECT -> "直连模式"
                                }
                                toastController.info("已切换为$label")
                            }
                            DesktopHotkeyAction.TOGGLE_WINDOW -> {
                                if (lifecycle.visible && !windowState.isMinimized) {
                                    trayPopoverAnchor = null
                                    windowState.isMinimized = true
                                } else {
                                    showMain()
                                }
                            }
                        }
                    }
                }
            }
            DisposableEffect(hotkeyManager) {
                onDispose { hotkeyManager.close() }
            }

            // Sleep/wake & network-switch self-healing (sweeps stale half-open sockets automatically)
            val recoveryMonitor = remember {
                DesktopRecoveryMonitor(
                    enabledProvider = { graph.settingsStore.current().autoRecoverOnWake && graph.controller.state.value.isRunning },
                    onRecover = { reason -> graph.controller.healAfterNetworkChange(reason) },
                )
            }
            DisposableEffect(recoveryMonitor) {
                recoveryMonitor.start()
                onDispose { recoveryMonitor.close() }
            }
            LaunchedEffect(
                settings.hotkeysEnabled,
                settings.hotkeyToggleProxy,
                settings.hotkeyCycleMode,
                settings.hotkeyToggleWindow,
            ) {
                withContext(Dispatchers.IO) {
                    val results = hotkeyManager.applyBindings(
                        enabled = settings.hotkeysEnabled,
                        bindings = mapOf(
                            DesktopHotkeyAction.TOGGLE_PROXY to settings.hotkeyToggleProxy,
                            DesktopHotkeyAction.CYCLE_MODE to settings.hotkeyCycleMode,
                            DesktopHotkeyAction.TOGGLE_WINDOW to settings.hotkeyToggleWindow,
                        ),
                    )
                    if (settings.hotkeysEnabled && results.values.count { it } != DesktopHotkeyAction.entries.size) {
                        withContext(Dispatchers.Main) { toastController.warning("部分全局快捷键注册失败，请检查快捷键冲突") }
                    }
                }
            }

            // Desktop Network Scenes Monitor (only active when enabled; 0% overhead when disabled)
            LaunchedEffect(settings.networkScenesEnabled, settings.wifiModeRules, settings.ethernetMode) {
                if (!settings.networkScenesEnabled) return@LaunchedEffect
                var lastAppliedNetKey: String? = null
                while (true) {
                    val info = DesktopNetworkSceneMonitor.detectCurrentNetwork()
                    val netKey = "${info.wifiSsid.orEmpty()}|${info.hasEthernet}"
                    if (netKey != lastAppliedNetKey) {
                        lastAppliedNetKey = netKey
                        val match = DesktopNetworkSceneMonitor.resolveSceneMode(info, settings.wifiModeRules, settings.ethernetMode)
                        if (match != null && graph.settingsStore.current().mode != match.second) {
                            graph.controller.setMode(match.second)
                            val modeName = when (match.second) {
                                ProxyMode.RULE -> "智能分流"
                                ProxyMode.GLOBAL -> "全局代理"
                                ProxyMode.DIRECT -> "直连模式"
                            }
                            toastController.info("已按网络「${match.first}」切换为$modeName")
                        }
                    }
                    kotlinx.coroutines.delay(8000L)
                }
            }
        }

        // Single Persistent Main Window — opaque HWND + native Windows 11 DWM rounded corners (DWMWCP_ROUND):
        // Opens immediately with DesktopLaunchCurtain, then reveals WispDesktopApp without ever recreating the HWND.
        if (lifecycle.visible) {
            val isMaximized = windowState.placement == WindowPlacement.Maximized
            Window(
                onCloseRequest = requestClose,
                state = windowState,
                title = "Wisp",
                icon = windowIconPainter,
                decoration = WindowDecoration.Undecorated(resizerThickness = if (isMaximized) 0.dp else 6.dp),
                transparent = false,
                resizable = true,
            ) {
                LaunchedEffect(window) {
                    window.minimumSize = Dimension(minOf(980, initialArea.width), minOf(640, initialArea.height))
                    updateTaskbarSafeMaximizedBounds(window)
                }
                LaunchedEffect(lifecycle.restoreRequest) {
                    if (lifecycle.restoreRequest > 0) {
                        window.toFront()
                        window.requestFocus()
                    }
                }

                val toggleMaximize = {
                    updateTaskbarSafeMaximizedBounds(window)
                    windowState.placement = if (isMaximized) WindowPlacement.Floating else WindowPlacement.Maximized
                }

                if (!graphReady) {
                    WispDesktopTheme(darkOverride = initialSettings.darkTheme, accentKey = initialSettings.accentTheme) {
                        WindowStyle(window, if (expectWelcome) true else LocalDesktopColors.current.dark, rounded = !isMaximized)
                        if (expectWelcome) DesktopCobaltPreloadStage() else DesktopLaunchCurtain()
                    }
                } else {
                    CompositionLocalProvider(LocalDesktopToast provides toastController) {
                        WispDesktopApp(
                            graph = graph,
                            toastController = toastController,
                            updates = updates,
                            lifecycle = lifecycle,
                            isMaximized = isMaximized,
                            curtainVisible = curtainVisible,
                            onMinimize = { windowState.isMinimized = true },
                            onToggleMaximize = toggleMaximize,
                            onClose = requestClose,
                        )
                    }
                }
            }
        }

        // Keep the tray peer and Compose surface alive, not the hidden panel's animations and collectors.
        if (graphReady && trayInstalled) {
            val anchor = trayPopoverAnchor
            val settings by graph.settingsStore.state.collectAsState()
            val trayStyle = settings.trayStyle
            val dismissAnchor: (TrayAnchor) -> Unit = { expected ->
                if (trayPopoverAnchor === expected) {
                    trayPopoverAnchor = null
                    trayPopoverClosedAt = System.nanoTime()
                }
            }
            val popover = remember { TrayPopoverWindow(dismissAnchor) }
            Window(
                visible = anchor != null,
                create = { popover.create(trayStyle) },
                dispose = popover::dispose,
                update = { popover.sync(it, anchor, trayStyle) },
                onPreviewKeyEvent = { ev ->
                    if (ev.key == Key.Escape) {
                        if (ev.type == KeyEventType.KeyDown) popover.dismissActive()
                        true
                    } else false
                },
            ) {
                WispDesktopTheme(darkOverride = settings.darkTheme, accentKey = settings.accentTheme) {
                    WindowStyle(window, LocalDesktopColors.current.dark, rounded = true, smallRadius = true)
                    if (anchor == null) return@WispDesktopTheme
                    val runtime by graph.controller.state.collectAsState()
                    val strings = remember(settings.language) { desktopStringsFor(settings.language) }
                    CompositionLocalProvider(LocalDesktopStrings provides strings) {
                    when (trayStyle) {
                        TrayStyle.PANEL -> WispTrayPanelContent(
                            graph = graph,
                            settings = settings,
                            profileState = graph.profileStore.state.collectAsState().value,
                            runtime = runtime,
                            onOpenMain = showMain,
                            onOpenSettings = {
                                lifecycle.settingsVisible = true
                                showMain()
                            },
                            onQuit = {
                                trayPopoverAnchor = null
                                lifecycle.quit()
                            },
                        )
                        TrayStyle.MENU -> WispTrayMenuContent(
                            graph = graph,
                            settings = settings,
                            runtime = runtime,
                            onOpenMain = showMain,
                            onDismiss = { dismissAnchor(anchor) },
                            onQuit = {
                                trayPopoverAnchor = null
                                lifecycle.quit()
                            },
                        )
                    }
                    }
                }
            }
        }
    }
}

// Composition can start before AWT creates a peer. Reapply on peer creation and resize
// (keeps Windows 10 RoundRectangle2D region clipping synchronized with window dimensions).
@Composable
private fun WindowStyle(window: java.awt.Window, dark: Boolean, rounded: Boolean = true, smallRadius: Boolean = false) {
    DisposableEffect(window, dark, rounded, smallRadius) {
        fun applyStyle() {
            WindowsDwmStyler.apply(window, dark, rounded, smallRadius)
        }
        val hierarchyListener = HierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() != 0L) applyStyle()
        }
        val resizeListener = object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = applyStyle()
            override fun componentShown(e: ComponentEvent) = applyStyle()
        }
        window.addHierarchyListener(hierarchyListener)
        window.addComponentListener(resizeListener)
        applyStyle()
        onDispose {
            window.removeHierarchyListener(hierarchyListener)
            window.removeComponentListener(resizeListener)
        }
    }
}

private fun updateTaskbarSafeMaximizedBounds(window: java.awt.Frame) {
    runCatching {
        val gc = window.graphicsConfiguration ?: return
        window.maximizedBounds = workArea(gc.bounds, Toolkit.getDefaultToolkit().getScreenInsets(gc))
    }
}

@Composable
internal fun WindowScope.WispDesktopApp(
    graph: DesktopAppGraph,
    toastController: DesktopToastController,
    lifecycle: DesktopWindowLifecycle,
    isMaximized: Boolean,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
    updates: DesktopUpdates,
    curtainVisible: Boolean = false,
) {
    val settings by graph.settingsStore.state.collectAsState()
    val profileState by graph.profileStore.state.collectAsState()
    val policyState by graph.policyStore.state.collectAsState()
    val accountState by graph.accountStore.state.collectAsState()
    val runtime by graph.controller.state.collectAsState()

    val navigation = remember { DesktopNavigation() }
    val activeTab = navigation.tab
    var shareTarget by remember { mutableStateOf<Pair<Node, String>?>(null) }
    var lastShareTarget by remember { mutableStateOf<Pair<Node, String>?>(null) }
    if (shareTarget != null) lastShareTarget = shareTarget
    val accountDialog = remember { AccountDialogState() }
    val profileProgress by graph.profileOperations.progress.collectAsState()
    val canSwitch = profileState.profiles.isNotEmpty() && profileProgress == null &&
        !accountDialog.visible && shareTarget == null
    var profileDropdownOpen by remember(activeTab, canSwitch) { mutableStateOf(false) }
    val signedInAtLaunch = remember(graph) { accountState.isSignedIn }
    val scope = rememberCoroutineScope()

    // Window-level drag & drop import for local .yaml / .json / .txt profile files
    DisposableEffect(window, graph) {
        val dropTarget = DropTarget(
            window,
            DnDConstants.ACTION_COPY,
            object : DropTargetAdapter() {
                override fun drop(dtde: DropTargetDropEvent) {
                    runCatching {
                        dtde.acceptDrop(DnDConstants.ACTION_COPY)
                        val transferable = dtde.transferable
                        if (!transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                            dtde.dropComplete(false)
                            return
                        }
                        @Suppress("UNCHECKED_CAST")
                        val files = (transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<java.io.File>).orEmpty()
                        val valid = files.filter(::isSupportedProfileDropFile)
                        if (valid.isEmpty()) {
                            toastController.warning("请拖入 10 MB 以内的 .yaml / .json / .txt 配置文件")
                            dtde.dropComplete(false)
                            return
                        }
                        val pending = graph.profileOperations.submit {
                            var imported = 0
                            for (f in valid) {
                                val text = f.readText(Charsets.UTF_8)
                                val res = graph.profileStore.importFromText(text, f.nameWithoutExtension)
                                if (res.isSuccess) imported++
                            }
                            if (imported > 0) graph.controller.reloadIfRunning()
                            imported
                        }
                        if (pending != null) {
                            scope.launch {
                                val count = pending.await()
                                if (count > 0) {
                                    toastController.success("已拖放导入 $count 个配置文件")
                                    lifecycle.settingsVisible = false
                                    navigation.select(DesktopTab.PROFILES)
                                } else {
                                    toastController.error("未能解析拖入的配置文件")
                                }
                            }
                        }
                        dtde.dropComplete(true)
                    }.onFailure {
                        runCatching { dtde.dropComplete(false) }
                    }
                }
            },
            true,
        )
        onDispose {
            dropTarget.isActive = false
            window.dropTarget = null
        }
    }

    LaunchedEffect(accountState.session?.accountId) {
        if (accountState.isSignedIn) {
            graph.cloudService.refreshProfile()
        }
    }
    val welcomeKind = if (lifecycle.welcomeDismissed || curtainVisible) null else resolveDesktopWelcomeKind(
        settings.lastSeenWelcomeVersion, signedIn = signedInAtLaunch,
    )

    val mainContentAlpha by animateFloatAsState(
        targetValue = if (curtainVisible) 0f else 1f,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
    )
    val mainContentScale by animateFloatAsState(
        targetValue = if (curtainVisible) 0.988f else 1f,
        animationSpec = tween(280, easing = FastOutSlowInEasing),
    )

    val strings = remember(settings.language) { desktopStringsFor(settings.language) }
    val avatarContext = remember(graph.paths.avatarsDir, runtime.isRunning, settings.mixedPort) {
        DesktopAvatarContext(
            avatarsDir = graph.paths.avatarsDir,
            localMixedPort = if (runtime.isRunning) graph.controller.runningMixedPort() else null,
        )
    }
    WispDesktopTheme(darkOverride = settings.darkTheme, accentKey = settings.accentTheme) {
        CompositionLocalProvider(
            LocalDesktopStrings provides strings,
            LocalDesktopAvatarContext provides avatarContext,
        ) {
        val c = LocalDesktopColors.current
        val s = LocalDesktopStrings.current
        WindowStyle(window, c.dark, rounded = !isMaximized)
        val canvasShape = RoundedCornerShape(if (isMaximized) 10.dp else 14.dp)

        val shell: @Composable () -> Unit = {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(mainContentAlpha)
                    .scale(mainContentScale)
                    .padding(top = 10.dp, end = 10.dp, bottom = 10.dp),
            ) {
                // Left Sidebar — Liquid Glass Shell
                Column(
                    modifier = Modifier
                        .width(230.dp)
                        .fillMaxHeight()
                        .padding(start = 14.dp, end = 12.dp, top = 4.dp, bottom = 2.dp),
                ) {
                    WindowDraggableArea {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 6.dp, end = 6.dp, top = 2.dp, bottom = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WispBrandMark(size = 28.dp)
                            Text(
                                "Wisp",
                                style = WispDesktopType.heading.copy(fontWeight = FontWeight.Bold),
                                color = c.ink,
                            )
                        }
                    }

                    // Top-Left Liquid-Glass Profile Switcher + Edit Pencil
                    val profHover = remember { MutableInteractionSource() }
                    val profHovered by profHover.collectIsHoveredAsState()
                    val profPressed by profHover.collectIsPressedAsState()
                    val profScale by animateFloatAsState(
                        if (profPressed) 0.985f else 1f,
                        spring(dampingRatio = 0.65f, stiffness = 500f),
                    )
                    val chevRot by animateFloatAsState(
                        targetValue = if (profileDropdownOpen) 180f else 0f,
                        animationSpec = tween(220, easing = FastOutSlowInEasing),
                    )
                    val profShape = RoundedCornerShape(12.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(profShape)
                            .background(if (profileDropdownOpen || profHovered) c.navActive else c.profilePickBg)
                            .border(
                                width = 0.9.dp,
                                brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.glassSpecularBot)),
                                shape = profShape,
                            )
                            .padding(start = 11.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(interactionSource = profHover, indication = null) {
                                    if (!canSwitch) {
                                        lifecycle.settingsVisible = false
                                        navigation.select(DesktopTab.PROFILES)
                                    } else {
                                        profileDropdownOpen = !profileDropdownOpen
                                    }
                                }
                                .scale(profScale)
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = profileState.activeProfile?.meta?.name ?: s.importConfig,
                                    style = WispDesktopType.bodyStrong,
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = profileState.activeProfile?.let { s.formatNodeCount(it.meta.nodeCount) } ?: s.clickToAdd,
                                    style = WispDesktopType.small,
                                    color = c.quiet,
                                )
                            }
                            if (profileState.profiles.isNotEmpty()) {
                                Icon(
                                    Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = "切换配置",
                                    tint = c.mid,
                                    modifier = Modifier.size(16.dp).rotate(chevRot),
                                )
                            }
                        }

                        // Quick Import (+) Button — Option A: '+' adds/imports profile, dropdown footer manages profiles.
                        val addBtnHover = remember { MutableInteractionSource() }
                        val addBtnHovered by addBtnHover.collectIsHoveredAsState()
                        val addBtnPressed by addBtnHover.collectIsPressedAsState()
                        val addBtnScale by animateFloatAsState(if (addBtnPressed) 0.90f else 1f, spring(0.65f, 520f))
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(interactionSource = addBtnHover, indication = null) {
                                    profileDropdownOpen = false
                                    lifecycle.settingsVisible = false
                                    navigation.select(DesktopTab.PROFILES)
                                }
                                .scale(addBtnScale)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (addBtnHovered) c.rowHover else Color.Transparent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = "导入配置",
                                tint = if (addBtnHovered) c.accent else c.mid,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    // Keep the footer reachable on short work areas, even with a full profile list.
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        // Animated In-Place Liquid-Glass Profile Switcher Dropdown
                        AnimatedVisibility(
                            visible = profileDropdownOpen,
                            enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(140)),
                        ) {
                            val dropShape = RoundedCornerShape(13.dp)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp)
                                    .shadow(
                                        elevation = if (c.dark) 8.dp else 5.dp,
                                        shape = dropShape,
                                        ambientColor = Color.Black.copy(alpha = if (c.dark) 0.45f else 0.10f),
                                        spotColor = Color.Black.copy(alpha = if (c.dark) 0.45f else 0.10f),
                                    )
                                    .clip(dropShape)
                                    .background(c.navActive)
                                    .border(
                                        width = 1.dp,
                                        brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.glassSpecularBot)),
                                        shape = dropShape,
                                    )
                                    .padding(6.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 220.dp)
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    profileState.profiles.forEach { p ->
                                        val isSel = p.id == profileState.activeProfileId
                                        val rowHover = remember(p.id) { MutableInteractionSource() }
                                        val hovered by rowHover.collectIsHoveredAsState()
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(9.dp))
                                                .background(if (isSel) c.rowActive else if (hovered) c.rowHover else Color.Transparent)
                                                .pointerHoverIcon(PointerIcon.Hand)
                                                .clickable(
                                                    enabled = profileDropdownOpen && canSwitch,
                                                    interactionSource = rowHover,
                                                    indication = null,
                                                ) {
                                                    profileDropdownOpen = false
                                                    if (!isSel) {
                                                        val res = graph.submitProfileEdit {
                                                            graph.profileStore.selectProfile(p.id)
                                                        } ?: return@clickable
                                                        scope.launch {
                                                            if (res.await()) toastController.info("已切换至「${p.name}」")
                                                            else toastController.error("切换配置失败")
                                                        }
                                                    }
                                                }
                                                .padding(horizontal = 9.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    text = p.name,
                                                    style = if (isSel) WispDesktopType.bodyStrong else WispDesktopType.caption,
                                                    color = if (isSel) c.accent else c.ink,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = buildString {
                                                        append(s.formatNodeCount(p.nodeCount))
                                                        p.quota?.remainingDays()?.let { d ->
                                                            append(" · ")
                                                            append(s.formatDaysLeft(d))
                                                        }
                                                    },
                                                    style = WispDesktopType.small,
                                                    color = c.quiet,
                                                )
                                            }
                                            if (isSel) {
                                                Icon(Icons.Rounded.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(14.dp))
                                            }
                                        }
                                    }
                                }

                                Box(Modifier.fillMaxWidth().padding(vertical = 3.dp, horizontal = 6.dp).height(1.dp).background(c.surfaceBorder))

                                val manageHover = remember { MutableInteractionSource() }
                                val manageHovered by manageHover.collectIsHoveredAsState()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(if (manageHovered) c.rowHover else Color.Transparent)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable(enabled = profileDropdownOpen, interactionSource = manageHover, indication = null) {
                                            profileDropdownOpen = false
                                            lifecycle.settingsVisible = false
                                            navigation.select(DesktopTab.PROFILES)
                                        }
                                        .padding(horizontal = 9.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(s.manageProfiles.removeSuffix(" ›"), style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold), color = c.accent)
                                    Text("›", style = WispDesktopType.bodyStrong, color = c.accent)
                                }
                            }
                        }

                        Spacer(Modifier.height(14.dp))

                        // Liquid-Glass Navigation Rail:
                        // Gently recedes into background while Profile Dropdown is open!
                        val navAlpha by animateFloatAsState(
                            targetValue = if (profileDropdownOpen) 0.24f else 1f,
                            animationSpec = tween(220, easing = FastOutSlowInEasing),
                        )
                        LiquidGlassSidebarNav(
                            activeTab = if (lifecycle.settingsVisible) null else activeTab,
                            modifier = Modifier.alpha(navAlpha),
                            onSelectTab = { tab ->
                                profileDropdownOpen = false
                                lifecycle.settingsVisible = false
                                navigation.select(tab)
                            },
                        )
                    }

                    // Bottom-Left Footer: STRICTLY ONE outer rounded card + Precision ExpertCore toggle + Settings gear.
                    val gearHover = remember { MutableInteractionSource() }
                    val gearHovered by gearHover.collectIsHoveredAsState()
                    val gearRot by animateFloatAsState(if (gearHovered) 30f else 0f, spring(0.7f, 380f))
                    val expertHover = remember { MutableInteractionSource() }
                    val expertHovered by expertHover.collectIsHoveredAsState()
                    val expertTint by animateColorAsState(
                        targetValue = when {
                            settings.expertMode -> c.accent
                            expertHovered -> c.ink
                            else -> c.mid
                        },
                        animationSpec = tween(180),
                    )
                    val updateReady = updates.available
                    val footerTooltipText: String? = when {
                        expertHovered -> if (settings.expertMode) {
                            s.tr("专家模式 · 点击切回标准", "Expert Mode · Switch to Standard")
                        } else {
                            s.tr("标准模式 · 点击切换专家工作台", "Standard · Switch to Expert")
                        }
                        gearHovered && updateReady != null -> s.formatUpdateTooltip(updateReady.versionName)
                        else -> null
                    }

                    AnimatedContent(
                        targetState = footerTooltipText,
                        transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(110)) },
                    ) { tip ->
                        if (tip == null) return@AnimatedContent
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            val tipShape = RoundedCornerShape(9.dp)
                            Text(
                                text = tip,
                                style = WispDesktopType.small.copy(fontWeight = FontWeight.Medium),
                                color = c.ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .shadow(4.dp, tipShape, ambientColor = Color.Black.copy(alpha = 0.14f), spotColor = Color.Black.copy(alpha = 0.14f))
                                    .clip(tipShape)
                                    .background(c.surface)
                                    .border(0.8.dp, c.surfaceBorder, tipShape)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }

                    val footerShape = RoundedCornerShape(14.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .shadow(
                                elevation = if (c.dark) 3.dp else 2.5.dp,
                                shape = footerShape,
                                ambientColor = Color.Black.copy(alpha = if (c.dark) 0.35f else 0.08f),
                                spotColor = Color.Black.copy(alpha = if (c.dark) 0.35f else 0.08f),
                            )
                            .clip(footerShape)
                            .background(c.accountBg)
                            .border(
                                width = 0.85.dp,
                                brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.glassSpecularBot)),
                                shape = footerShape,
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val accHover = remember { MutableInteractionSource() }
                        val sess = accountState.session
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .hoverable(accHover)
                                .clickable(interactionSource = accHover, indication = null) {
                                    profileDropdownOpen = false
                                    accountDialog.open()
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (sess != null) {
                                DesktopAccountAvatar(
                                    username = sess.username,
                                    avatarUrl = sess.avatarUrl,
                                    size = 28.dp,
                                )
                                Text(
                                    text = sess.username,
                                    style = WispDesktopType.bodyStrong,
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(c.surfaceSubtle),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PersonOutline,
                                        contentDescription = null,
                                        tint = c.mid,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                Text(
                                    text = s.notSignedIn,
                                    style = WispDesktopType.bodyMedium,
                                    color = c.mid,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .semantics { contentDescription = s.tr("专家模式", "Expert Mode") }
                                    .toggleable(
                                        value = settings.expertMode,
                                        interactionSource = expertHover,
                                        indication = null,
                                        role = Role.Switch,
                                    ) {
                                        val result = graph.changeExpertMode()
                                        scope.launch {
                                            when (result.await()) {
                                                true -> toastController.info(s.tr("已开启专家模式", "Expert Mode enabled"))
                                                false -> toastController.info(s.tr("已切回标准模式", "Switched to Standard Mode"))
                                                null -> toastController.error(s.tr("未能切换专家模式", "Failed to switch mode"))
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                com.wisp.desktop.ui.components.ExpertCoreIcon(
                                    active = settings.expertMode,
                                    tint = expertTint,
                                    size = 17.dp,
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(interactionSource = gearHover, indication = null) {
                                        profileDropdownOpen = false
                                        lifecycle.settingsVisible = !lifecycle.settingsVisible
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Settings,
                                    contentDescription = s.settingsTitle,
                                    tint = if (lifecycle.settingsVisible) c.accent else if (gearHovered) c.ink else c.mid,
                                    modifier = Modifier
                                        .size(17.dp)
                                        .rotate(gearRot),
                                )
                                if (updateReady != null) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(c.accent)
                                            .border(1.2.dp, c.accountBg, CircleShape),
                                    )
                                }
                            }
                        }
                    }
                }

                // Right Inset Floating Rounded Workspace Canvas with top specular rim
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .shadow(
                            elevation = if (c.dark) 6.dp else 4.dp,
                            shape = canvasShape,
                            ambientColor = Color.Black.copy(alpha = if (c.dark) 0.36f else 0.07f),
                            spotColor = Color.Black.copy(alpha = if (c.dark) 0.36f else 0.07f),
                        )
                        .clip(canvasShape)
                        .background(c.canvas)
                        .border(
                            width = 1.dp,
                            brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.canvasBorder)),
                            shape = canvasShape,
                        ),
                ) {
                    WindowDraggableArea {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .padding(start = 26.dp, end = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val topbarTitle = if (lifecycle.settingsVisible) s.settingsTitle else when (activeTab) {
                                DesktopTab.OVERVIEW -> s.navOverview
                                DesktopTab.PROXIES -> s.navProxies
                                DesktopTab.PROFILES -> s.navProfiles
                                DesktopTab.RULES -> s.navRules
                                DesktopTab.ACTIVITY -> s.navActivity
                                DesktopTab.DIAGNOSTICS -> s.navDiagnostics
                            }
                            Text(topbarTitle, style = WispDesktopType.topbar, color = c.ink)
                            Spacer(Modifier.weight(1f))

                            if (lifecycle.settingsVisible || activeTab != DesktopTab.OVERVIEW) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .pointerHoverIcon(if (runtime.isBusy) PointerIcon.Default else PointerIcon.Hand)
                                        .clickable(
                                            enabled = !runtime.isBusy,
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) { graph.controller.setRunning(!runtime.isRunning) }
                                        .padding(end = 12.dp),
                                ) {
                                    Box(
                                        Modifier.size(6.dp).clip(CircleShape)
                                            .background(if (runtime.isRunning) c.success else c.quiet),
                                    )
                                    val topText = when {
                                        !runtime.isRunning -> "未连接"
                                        activeTab == DesktopTab.ACTIVITY ->
                                            "↓ ${DesktopFormat.rateCompact(runtime.downBps)}  ↑ ${DesktopFormat.rateCompact(runtime.upBps)}"
                                        else -> "运行中"
                                    }
                                    Text(topText, style = WispDesktopType.caption.copy(fontWeight = FontWeight.Medium), color = c.mid)
                                }
                            }

                            val themeIconRot by animateFloatAsState(
                                targetValue = if (c.dark) 180f else 0f,
                                animationSpec = spring(dampingRatio = 0.72f, stiffness = 320f),
                            )
                            TopbarIconButton(
                                icon = if (c.dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                                contentDescription = "切换主题",
                                iconRotation = themeIconRot,
                                onClick = {
                                    scope.launch {
                                        graph.settingsStore.update { it.copy(darkTheme = !c.dark) }
                                    }
                                },
                            )

                            Spacer(Modifier.width(10.dp))

                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TopbarIconButton(
                                    icon = Icons.Rounded.Remove,
                                    contentDescription = "最小化",
                                    iconSize = 15.dp,
                                    onClick = onMinimize,
                                )
                                TopbarIconButton(
                                    icon = if (isMaximized) Icons.Rounded.FilterNone else Icons.Rounded.CropSquare,
                                    contentDescription = if (isMaximized) "还原" else "最大化",
                                    iconSize = 13.dp,
                                    onClick = onToggleMaximize,
                                )
                                TopbarIconButton(
                                    icon = Icons.Rounded.Close,
                                    contentDescription = "关闭",
                                    iconSize = 15.dp,
                                    dangerHover = true,
                                    onClick = onClose,
                                )
                            }
                        }
                    }

                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        if (lifecycle.settingsVisible) {
                            SettingsScreen(
                                graph = graph,
                                settings = settings,
                                runtime = runtime,
                                availableUpdate = updates.available,
                                checkingUpdate = updates.checking,
                                onCheckUpdate = updates.refresh,
                                onQuitForUpdate = { lifecycle.quit() },
                            )
                        } else {
                            when (activeTab) {
                                DesktopTab.OVERVIEW -> OverviewScreen(
                                    graph = graph,
                                    settings = settings,
                                    profileState = profileState,
                                    runtime = runtime,
                                    onOpenProxies = { groupId ->
                                        navigation.openProxies(profileState.activeProfileId, groupId)
                                    },
                                    onOpenActivity = { navigation.select(DesktopTab.ACTIVITY) },
                                    onOpenImportProfile = { navigation.select(DesktopTab.PROFILES) },
                                    onOpenDiagnostics = { navigation.select(DesktopTab.DIAGNOSTICS) },
                                )
                                DesktopTab.PROXIES -> ProxiesScreen(
                                    graph = graph,
                                    profileState = profileState,
                                    runtime = runtime,
                                    initialGroupId = navigation.initialGroup(profileState.activeProfileId),
                                    onOpenImportProfile = { navigation.select(DesktopTab.PROFILES) },
                                    onShareNode = { node, link -> shareTarget = node to link },
                                )
                                DesktopTab.PROFILES -> ProfilesScreen(
                                    graph = graph,
                                    profileState = profileState,
                                )
                                DesktopTab.RULES -> RulesScreen(
                                    graph = graph,
                                    policy = policyState,
                                    profileState = profileState,
                                )
                                DesktopTab.ACTIVITY -> ActivityScreen(
                                    graph = graph,
                                    runtime = runtime,
                                )
                                DesktopTab.DIAGNOSTICS -> DiagnosticsScreen(
                                    graph = graph,
                                    settings = settings,
                                    policy = policyState,
                                    profileState = profileState,
                                    runtime = runtime,
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = accountDialog.visible,
                enter = fadeIn(tween(180, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(140)),
            ) {
                val opening = accountDialog.opening
                key(opening, accountState.sessionEpoch) {
                    AccountCloudDialog(graph, accountState, scope, visibilityScope = this) { accountDialog.dismiss(opening) }
                }
            }
            AnimatedVisibility(
                visible = shareTarget != null,
                enter = fadeIn(tween(180, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(140)),
            ) {
                val target = shareTarget ?: lastShareTarget ?: return@AnimatedVisibility
                NodeShareDialog(
                    node = target.first,
                    shareLink = target.second,
                    visibilityScope = this,
                    onDismiss = { shareTarget = null },
                )
            }
        }

        // Opaque edge-to-edge shell; Windows 11 DWM natively antialiases outer corners & shadow.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(c.shell)
                .onPreviewKeyEvent { event ->
                    if (profileDropdownOpen && event.key == Key.Escape) {
                        profileDropdownOpen = false
                        true
                    } else false
                },
        ) {
            // Do not leave a focusable, clickable shell behind the opaque launch screens.
            if (!curtainVisible && welcomeKind == null) shell()

            AnimatedVisibility(
                visible = welcomeKind != null,
                enter = fadeIn(tween(240, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(260, easing = FastOutSlowInEasing)),
            ) {
                val activeKind = remember { welcomeKind } ?: return@AnimatedVisibility
                DesktopWelcomeOverlay(
                    kind = activeKind,
                    graph = graph,
                    authScope = scope,
                    onMinimize = onMinimize,
                    onClose = onClose,
                    exiting = welcomeKind == null,
                    onFinish = { lifecycle.dismissWelcome(graph) },
                )
            }

            AnimatedVisibility(
                visible = curtainVisible,
                enter = fadeIn(tween(1)),
                exit = fadeOut(tween(240, easing = FastOutSlowInEasing)),
            ) {
                DesktopLaunchCurtain()
            }

            DesktopToastHost(
                controller = toastController,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
        }
    }
}

/**
 * Liquid-Glass Sidebar Navigation with:
 * - One continuous spring-animated Active Glass Pill gliding between tabs (zero telegraphic jump).
 * - One pointer-tracking Frosted Hover Lens smoothly gliding under the cursor as you sweep across items.
 * - Tactile press-down micro-scale (0.975f) on every click.
 */
@Composable
private fun LiquidGlassSidebarNav(
    activeTab: DesktopTab?,
    modifier: Modifier = Modifier,
    onSelectTab: (DesktopTab) -> Unit,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val itemHeight = 42.dp
    val itemGap = 4.dp
    val stride = itemHeight + itemGap
    val pillShape = RoundedCornerShape(12.dp)

    val selectedIndex = activeTab?.let { DesktopTab.entries.indexOf(it) } ?: -1
    var hoveredIndex by remember { mutableStateOf<Int?>(null) }
    var lastHoveredIndex by remember { mutableStateOf(selectedIndex.coerceAtLeast(0)) }

    val activeY by animateDpAsState(
        targetValue = stride * selectedIndex.coerceAtLeast(0),
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f),
    )
    val hoverY by animateDpAsState(
        targetValue = stride * (hoveredIndex ?: lastHoveredIndex),
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 460f),
    )
    val hoverAlpha by animateFloatAsState(
        targetValue = if (hoveredIndex != null && hoveredIndex != selectedIndex) 1f else 0f,
        animationSpec = tween(160, easing = FastOutSlowInEasing),
    )

    Box(modifier = modifier.fillMaxWidth()) {
        // 1. Pointer-tracking Liquid-Glass Hover Lens (glides smoothly under mouse sweep)
        if (hoverAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .offset(y = hoverY)
                    .fillMaxWidth()
                    .height(itemHeight)
                    .alpha(hoverAlpha)
                    .clip(pillShape)
                    .background(c.glassLens)
                    .border(
                        width = 0.8.dp,
                        brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.glassSpecularBot)),
                        shape = pillShape,
                    ),
            )
        }

        // 2. Shared Floating Liquid-Glass Active Indicator
        if (selectedIndex >= 0) {
            Box(
                modifier = Modifier
                    .offset(y = activeY)
                    .fillMaxWidth()
                    .height(itemHeight)
                    .shadow(
                        elevation = if (c.dark) 4.dp else 3.dp,
                        shape = pillShape,
                        ambientColor = Color.Black.copy(alpha = if (c.dark) 0.38f else 0.09f),
                        spotColor = Color.Black.copy(alpha = if (c.dark) 0.38f else 0.09f),
                    )
                    .clip(pillShape)
                    .background(c.navActive)
                    .border(
                        width = 0.9.dp,
                        brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.glassSpecularBot)),
                        shape = pillShape,
                    ),
            )
        }

        // 3. Foreground Nav Labels with Tactile Press Physics (pure icon + label, zero clutter counts)
        Column(verticalArrangement = Arrangement.spacedBy(itemGap)) {
            DesktopTab.entries.forEachIndexed { idx, tab ->
                val selected = idx == selectedIndex
                val interaction = remember { MutableInteractionSource() }
                val isHovered by interaction.collectIsHoveredAsState()
                val isPressed by interaction.collectIsPressedAsState()

                LaunchedEffect(isHovered) {
                    if (isHovered) {
                        hoveredIndex = idx
                        lastHoveredIndex = idx
                    } else if (hoveredIndex == idx) {
                        hoveredIndex = null
                    }
                }

                val pressScale by animateFloatAsState(
                    targetValue = if (isPressed) 0.972f else 1f,
                    animationSpec = spring(dampingRatio = 0.65f, stiffness = 520f),
                )
                val iconTint by animateColorAsState(if (selected) c.accent else if (isHovered) c.ink else c.mid, tween(150))
                val labelColor by animateColorAsState(if (selected || isHovered) c.ink else c.mid, tween(150))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(interactionSource = interaction, indication = null) { onSelectTab(tab) }
                        .scale(pressScale)
                        .clip(pillShape)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(16.5.dp),
                    )
                    val tabLabel = when (tab) {
                        DesktopTab.OVERVIEW -> s.navOverview
                        DesktopTab.PROXIES -> s.navProxies
                        DesktopTab.PROFILES -> s.navProfiles
                        DesktopTab.RULES -> s.navRules
                        DesktopTab.ACTIVITY -> s.navActivity
                        DesktopTab.DIAGNOSTICS -> s.navDiagnostics
                    }
                    Text(
                        text = tabLabel,
                        style = if (selected) WispDesktopType.bodyStrong else WispDesktopType.bodyMedium,
                        color = labelColor,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun TopbarIconButton(
    icon: ImageVector,
    contentDescription: String,
    iconSize: androidx.compose.ui.unit.Dp = 16.dp,
    iconRotation: Float = 0f,
    dangerHover: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.90f else 1f, spring(0.65f, 520f))
    val bg by animateColorAsState(
        when {
            hovered && dangerHover -> c.red.copy(alpha = 0.14f)
            hovered -> c.rowHover
            else -> Color.Transparent
        },
        tween(110),
    )
    val tint by animateColorAsState(
        when {
            hovered && dangerHover -> c.red
            hovered -> c.ink
            else -> c.mid
        },
        tween(110),
    )
    Box(
        modifier = Modifier
            .size(28.dp)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .scale(scale)
            .clip(RoundedCornerShape(8.dp))
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize).rotate(iconRotation),
        )
    }
}

/** Loads the official multi-DPI Wisp icon PNG from classpath resources (with safe fallback). */
internal fun loadWispIcon(resourcePath: String): BufferedImage {
    val loaded = runCatching {
        object {}.javaClass.classLoader.getResourceAsStream(resourcePath)?.use { ImageIO.read(it) }
    }.getOrNull()
    if (loaded != null) return loaded

    val size = 64
    val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val g = img.createGraphics()
    g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
    g.paint = java.awt.GradientPaint(0f, 0f, java.awt.Color(0x4D, 0xA8, 0xFF), size.toFloat(), size.toFloat(), java.awt.Color(0x0A, 0x48, 0xB8))
    g.fillRoundRect(3, 3, size - 6, size - 6, 16, 16)
    g.dispose()
    return img
}
