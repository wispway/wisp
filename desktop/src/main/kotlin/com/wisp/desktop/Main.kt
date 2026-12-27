package com.wisp.desktop

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPainter
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.WindowsTrayController
import com.wisp.desktop.ui.dialogs.AccountCloudDialog
import com.wisp.desktop.ui.dialogs.ProfilesDialog
import com.wisp.desktop.ui.dialogs.SettingsDialog
import com.wisp.desktop.ui.screens.ActivityScreen
import com.wisp.desktop.ui.screens.OverviewScreen
import com.wisp.desktop.ui.screens.ProxiesScreen
import com.wisp.desktop.ui.screens.RulesScreen
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopTheme
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.Insets
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.image.BufferedImage
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

private enum class DesktopTab(val title: String, val icon: ImageVector) {
    OVERVIEW("概览", Icons.Outlined.Home),
    PROXIES("代理", Icons.Outlined.Language),
    RULES("分流", Icons.Outlined.Tune),
    ACTIVITY("活动", Icons.AutoMirrored.Outlined.ShowChart),
}

// Recovery, the proxy backup and the running config belong to a single desktop instance.
internal fun acquireInstance(root: Path): FileChannel? {
    Files.createDirectories(root)
    val channel = FileChannel.open(root.resolve("desktop.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
    try {
        if (channel.tryLock() != null) return channel
    } catch (_: OverlappingFileLockException) {
        // The same JVM already owns it.
    } catch (ex: Exception) {
        channel.close()
        throw ex
    }
    channel.close()
    return null
}

internal class DesktopWindowLifecycle {
    var visible by mutableStateOf(true)
        private set
    var quitting by mutableStateOf(false)
        private set
    var restoreRequest by mutableStateOf(0)
        private set

    fun show() {
        if (quitting) return
        visible = true
        restoreRequest++
    }

    fun close(minimizeToTray: Boolean, trayInstalled: Boolean) {
        if (minimizeToTray && trayInstalled) visible = false else quit()
    }

    fun quit() {
        visible = false
        quitting = true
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
fun main() {
    val graph = DesktopAppGraph()
    val instance = acquireInstance(graph.paths.rootDir.toPath()) ?: return
    try {
        runBlocking { graph.initialize() }
    } catch (ex: java.io.IOException) {
        instance.close()
        javax.swing.JOptionPane.showMessageDialog(null, ex.message, "Wisp", javax.swing.JOptionPane.ERROR_MESSAGE)
        return
    }
    Runtime.getRuntime().addShutdownHook(Thread {
        instance.use { graph.shutdownBlocking() }
    })

    application {
        val lifecycle = remember { DesktopWindowLifecycle() }
        if (lifecycle.quitting) {
            // Dispose the UI and tray, then wait for proxy restoration without blocking the EDT.
            LaunchedEffect(Unit) {
                try {
                    graph.shutdown()
                } finally {
                    exitApplication()
                }
            }
            return@application
        }
        val runtime by graph.controller.state.collectAsState()
        val initialArea = remember {
            val gc = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
            workArea(gc.bounds, Toolkit.getDefaultToolkit().getScreenInsets(gc))
        }
        val windowState = rememberWindowState(size = initialWindowSize(initialArea))
        val appIconImage = remember { createWispTrayIcon() }
        val appIconPainter = remember(appIconImage) { appIconImage.toPainter() }

        val trayController = remember {
            WindowsTrayController(
                iconImage = appIconImage,
                isRunningProvider = { graph.controller.state.value.isRunning },
                currentModeProvider = { graph.settingsStore.current().mode },
                onShowWindow = {
                    windowState.isMinimized = false
                    lifecycle.show()
                },
                onSetRunning = { graph.controller.setRunning(it) },
                onSelectMode = { mode -> graph.controller.setMode(mode) },
                onQuit = lifecycle::quit,
            )
        }
        DisposableEffect(trayController) {
            trayController.install()
            onDispose { trayController.dispose() }
        }
        LaunchedEffect(runtime.isRunning) {
            trayController.updateTooltip(runtime.isRunning)
        }

        val requestClose = {
            lifecycle.close(graph.settingsStore.current().minimizeToTray, trayController.isInstalled)
        }

        if (lifecycle.visible) {
            val isMaximized = windowState.placement == WindowPlacement.Maximized
            Window(
                onCloseRequest = requestClose,
                state = windowState,
                title = "Wisp",
                icon = appIconPainter,
                // Compose already supplies the eight resize handles for undecorated windows.
                decoration = WindowDecoration.Undecorated(resizerThickness = if (isMaximized) 0.dp else 6.dp),
                transparent = true,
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

                WispDesktopApp(
                    graph = graph,
                    isMaximized = isMaximized,
                    onMinimize = { windowState.isMinimized = true },
                    onToggleMaximize = toggleMaximize,
                    onClose = requestClose,
                )
            }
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
fun WindowScope.WispDesktopApp(
    graph: DesktopAppGraph,
    isMaximized: Boolean,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
) {
    val settings by graph.settingsStore.state.collectAsState()
    val profileState by graph.profileStore.state.collectAsState()
    val policyState by graph.policyStore.state.collectAsState()
    val accountState by graph.accountStore.state.collectAsState()
    val runtime by graph.controller.state.collectAsState()

    var activeTab by remember { mutableStateOf(DesktopTab.OVERVIEW) }
    var showProfilesDialog by remember { mutableStateOf(false) }
    var showAccountDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    WispDesktopTheme(darkOverride = settings.darkTheme) {
        val c = LocalDesktopColors.current
        val outerRadius = if (isMaximized) 0.dp else 18.dp
        val outerShape = RoundedCornerShape(outerRadius)
        val canvasShape = RoundedCornerShape(if (isMaximized) 12.dp else 16.dp)

        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(if (isMaximized) 0.dp else 6.dp)
                    .then(
                        if (!isMaximized) {
                            Modifier.shadow(
                                elevation = if (c.dark) 12.dp else 10.dp,
                                shape = outerShape,
                                ambientColor = Color.Black.copy(alpha = if (c.dark) 0.55f else 0.18f),
                                spotColor = Color.Black.copy(alpha = if (c.dark) 0.55f else 0.18f),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .clip(outerShape)
                    .background(c.shell)
                    .border(if (isMaximized) 0.dp else 1.dp, c.shellBorder, outerShape),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 10.dp, end = 10.dp, bottom = 10.dp),
                ) {
                    // Left Sidebar — sits cleanly on the cool-mist shell (zero vertical divider line)
                    Column(
                        modifier = Modifier
                            .width(226.dp)
                            .fillMaxHeight()
                            .padding(start = 16.dp, end = 14.dp, top = 6.dp, bottom = 2.dp),
                    ) {
                        // Draggable Brand Header
                        WindowDraggableArea {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 6.dp, end = 6.dp, top = 2.dp, bottom = 18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .shadow(
                                            elevation = 4.dp,
                                            shape = RoundedCornerShape(9.dp),
                                            ambientColor = c.accent.copy(alpha = 0.35f),
                                            spotColor = c.accent.copy(alpha = 0.35f),
                                        )
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(
                                            Brush.linearGradient(
                                                listOf(Color(0xFF4EA8FF), Color(0xFF0066FF), Color(0xFF0046B8)),
                                            ),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "W",
                                        style = WispDesktopType.bodyStrong.copy(fontWeight = FontWeight.ExtraBold),
                                        color = Color.White,
                                    )
                                }
                                Text(
                                    "Wisp",
                                    style = WispDesktopType.heading.copy(fontWeight = FontWeight.Bold),
                                    color = c.ink,
                                )
                            }
                        }

                        // Soft Profile Switcher
                        val profHover = remember { MutableInteractionSource() }
                        val profHovered by profHover.collectIsHoveredAsState()
                        val profBg by animateColorAsState(
                            if (profHovered) c.rowHover else c.profilePickBg,
                            tween(120),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(11.dp))
                                .background(profBg)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .hoverable(profHover)
                                .clickable(interactionSource = profHover, indication = null) { showProfilesDialog = true }
                                .padding(horizontal = 11.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = profileState.activeProfile?.meta?.name ?: "导入订阅配置",
                                    style = WispDesktopType.bodyStrong,
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = profileState.activeProfile?.let { "${it.meta.nodeCount} 节点" } ?: "点击添加",
                                    style = WispDesktopType.small,
                                    color = c.quiet,
                                )
                            }
                            Icon(
                                Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = c.quiet,
                                modifier = Modifier.size(16.dp),
                            )
                        }

                        Spacer(Modifier.height(14.dp))

                        // Pure 4-Item Navigation
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            DesktopTab.entries.forEach { tab ->
                                val count = when (tab) {
                                    DesktopTab.PROXIES -> profileState.activeProfile?.meta?.nodeCount?.takeIf { it > 0 }?.toString()
                                    DesktopTab.ACTIVITY -> runtime.connections.size.takeIf { it > 0 }?.toString()
                                    else -> null
                                }
                                SidebarNavItem(
                                    tab = tab,
                                    selected = activeTab == tab,
                                    count = count,
                                    onClick = { activeTab = tab },
                                )
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        // Bottom-Left Footer: STRICTLY ONE outer rounded card + bare Settings gear icon.
                        // Signed out -> simple "未登录"; Signed in -> simple username (no sync chatter or middots).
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
                                .border(0.75.dp, c.surfaceBorder, footerShape)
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
                                    .clickable(interactionSource = accHover, indication = null) { showAccountDialog = true },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (sess != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(Color(0xFF56B2FF), Color(0xFF0A7AFF), Color(0xFF004EC4)),
                                                ),
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = sess.username.firstOrNull()?.uppercaseChar()?.toString() ?: "W",
                                            style = WispDesktopType.caption.copy(fontWeight = FontWeight.Bold),
                                            color = Color.White,
                                        )
                                    }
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
                                            .background(c.surface),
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
                                        text = "未登录",
                                        style = WispDesktopType.bodyMedium,
                                        color = c.mid,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            // Bare Settings gear icon (NO box, NO border)
                            val gearHover = remember { MutableInteractionSource() }
                            val gearHovered by gearHover.collectIsHoveredAsState()
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = "设置",
                                tint = if (gearHovered) c.ink else c.mid,
                                modifier = Modifier
                                    .size(17.dp)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .hoverable(gearHover)
                                    .clickable(interactionSource = gearHover, indication = null) { showSettingsDialog = true },
                            )
                        }
                    }

                    // Right Inset Floating Rounded Workspace Canvas (Arc / Linear / macOS feel)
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
                            .border(1.dp, c.canvasBorder, canvasShape),
                    ) {
                        // Integrated Undecorated Topbar (smooth drag to move, zero bottom divider)
                        WindowDraggableArea {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .padding(start = 26.dp, end = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(activeTab.title, style = WispDesktopType.topbar, color = c.ink)
                                Spacer(Modifier.weight(1f))

                                if (activeTab != DesktopTab.OVERVIEW) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                            ) { graph.controller.toggleStartStop() }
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

                                TopbarIconButton(
                                    icon = if (c.dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                                    contentDescription = "切换主题",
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

                        // Active Page
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            when (activeTab) {
                                DesktopTab.OVERVIEW -> OverviewScreen(
                                    graph = graph,
                                    settings = settings,
                                    profileState = profileState,
                                    runtime = runtime,
                                    onOpenProxies = { activeTab = DesktopTab.PROXIES },
                                    onOpenActivity = { activeTab = DesktopTab.ACTIVITY },
                                    onOpenImportProfile = { showProfilesDialog = true },
                                )
                                DesktopTab.PROXIES -> ProxiesScreen(
                                    graph = graph,
                                    profileState = profileState,
                                    runtime = runtime,
                                    onOpenImportProfile = { showProfilesDialog = true },
                                )
                                DesktopTab.RULES -> RulesScreen(
                                    graph = graph,
                                    policy = policyState,
                                )
                                DesktopTab.ACTIVITY -> ActivityScreen(
                                    graph = graph,
                                    runtime = runtime,
                                )
                            }
                        }
                    }
                }

                if (showProfilesDialog) {
                    ProfilesDialog(graph, profileState) { showProfilesDialog = false }
                }
                if (showAccountDialog) {
                    // Discard the previous account's forms, snapshots and in-flight UI callbacks.
                    key(accountState.sessionEpoch) {
                        AccountCloudDialog(graph, accountState) { showAccountDialog = false }
                    }
                }
                if (showSettingsDialog) {
                    SettingsDialog(graph, settings, runtime) { showSettingsDialog = false }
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
    dangerHover: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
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
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(iconSize))
    }
}

@Composable
private fun SidebarNavItem(
    tab: DesktopTab,
    selected: Boolean,
    count: String?,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(11.dp)
    val bg by animateColorAsState(
        when {
            selected -> c.navActive
            hovered -> c.rowHover
            else -> Color.Transparent
        },
        tween(130),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selected) {
                    Modifier.shadow(
                        elevation = if (c.dark) 3.dp else 2.dp,
                        shape = shape,
                        ambientColor = Color.Black.copy(alpha = if (c.dark) 0.35f else 0.08f),
                        spotColor = Color.Black.copy(alpha = if (c.dark) 0.35f else 0.08f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(bg)
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = tab.icon,
            contentDescription = null,
            tint = if (selected) c.accent else c.mid,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = tab.title,
            style = if (selected) WispDesktopType.bodyStrong else WispDesktopType.bodyMedium,
            color = if (selected) c.ink else c.mid,
            modifier = Modifier.weight(1f),
        )
        if (!count.isNullOrBlank()) {
            Text(
                text = count,
                style = WispDesktopType.small,
                color = if (selected) c.accent else c.quiet,
            )
        }
    }
}

/** Generates a crisp 64x64 Cobalt Wisp squircle icon for the Windows system tray and taskbar. */
private fun createWispTrayIcon(): BufferedImage {
    val size = 64
    val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val g = img.createGraphics()
    g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
    g.paint = java.awt.GradientPaint(0f, 0f, java.awt.Color(0x4E, 0xA8, 0xFF), size.toFloat(), size.toFloat(), java.awt.Color(0x00, 0x46, 0xB8))
    g.fillRoundRect(4, 4, size - 8, size - 8, 18, 18)
    g.color = java.awt.Color.WHITE
    g.font = java.awt.Font("SansSerif", java.awt.Font.BOLD, 34)
    val fm = g.fontMetrics
    val text = "W"
    val x = (size - fm.stringWidth(text)) / 2
    val y = (size - fm.height) / 2 + fm.ascent
    g.drawString(text, x, y)
    g.dispose()
    return img
}
