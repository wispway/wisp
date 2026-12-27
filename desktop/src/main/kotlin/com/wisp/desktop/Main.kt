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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import com.wisp.core.compile.ProxyMode
import com.wisp.desktop.data.DesktopSyncStatus
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.HairlineH
import com.wisp.desktop.ui.components.HairlineV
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
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.awt.Dimension
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import androidx.compose.ui.graphics.toPainter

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
        var windowVisible by remember { mutableStateOf(true) }
        val settings by graph.settingsStore.state.collectAsState()
        val runtime by graph.controller.state.collectAsState()
        val windowState = rememberWindowState(size = DpSize(1280.dp, 800.dp))
        val trayState = rememberTrayState()
        val trayIcon = remember { createWispTrayIcon().toPainter() }

        Tray(
            state = trayState,
            icon = trayIcon,
            tooltip = if (runtime.isRunning) "Wisp · 运行中" else "Wisp",
            onAction = { windowVisible = true },
            menu = {
                Item("显示主窗口", onClick = { windowVisible = true })
                Separator()
                Item(
                    text = if (runtime.isRunning) "停止代理" else "启动代理",
                    onClick = { graph.controller.toggleStartStop() },
                )
                Item("智能分流", onClick = { graph.controller.setMode(ProxyMode.RULE) })
                Item("全局代理", onClick = { graph.controller.setMode(ProxyMode.GLOBAL) })
                Item("直连模式", onClick = { graph.controller.setMode(ProxyMode.DIRECT) })
                Separator()
                Item(
                    text = "退出 Wisp",
                    onClick = {
                        graph.shutdownBlocking()
                        exitApplication()
                    },
                )
            },
        )

        if (windowVisible) {
            Window(
                onCloseRequest = {
                    if (settings.minimizeToTray) {
                        windowVisible = false
                    } else {
                        graph.shutdownBlocking()
                        exitApplication()
                    }
                },
                state = windowState,
                title = "Wisp",
                icon = trayIcon,
            ) {
                LaunchedEffect(Unit) {
                    window.minimumSize = Dimension(980, 640)
                }
                WispDesktopApp(graph = graph)
            }
        }
    }
}

@Composable
fun WispDesktopApp(graph: DesktopAppGraph) {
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
        Box(Modifier.fillMaxSize().background(c.bg)) {
            Row(Modifier.fillMaxSize()) {
                // Left Sidebar (218dp — Clean tonal plane, pure 4-item nav, bottom-left single outer box + bare settings gear)
                Column(
                    modifier = Modifier
                        .width(218.dp)
                        .fillMaxHeight()
                        .background(c.sidebar)
                        .padding(start = 14.dp, end = 14.dp, top = 18.dp, bottom = 14.dp),
                ) {
                    // Brand Row
                    Row(
                        modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(7.5.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(Color(0xFF4CA8FF), Color(0xFF0066FF), Color(0xFF0547B3)),
                                    ),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("W", style = WispDesktopType.bodyStrong.copy(fontWeight = FontWeight.ExtraBold), color = Color.White)
                        }
                        Text("Wisp", style = WispDesktopType.heading.copy(fontWeight = FontWeight.Bold), color = c.ink)
                    }

                    // Borderless Profile Switcher Row
                    val profHover = remember { MutableInteractionSource() }
                    val profHovered by profHover.collectIsHoveredAsState()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (profHovered) c.hover else Color.Transparent)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .hoverable(profHover)
                            .clickable(interactionSource = profHover, indication = null) { showProfilesDialog = true }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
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
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = c.quiet, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    HairlineH(soft = true)
                    Spacer(Modifier.height(10.dp))

                    // Pure 4-Item Middle Navigation
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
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

                    // Bottom-Left Footer: STRICTLY ONE outer box, bare frameless Settings gear icon on right!
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.bg)
                            .border(1.dp, c.hairline, RoundedCornerShape(12.dp))
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val accHover = remember { MutableInteractionSource() }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .hoverable(accHover)
                                .clickable(interactionSource = accHover, indication = null) { showAccountDialog = true },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            val sess = accountState.session
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (sess != null) {
                                            Brush.linearGradient(listOf(Color(0xFF52B0FF), Color(0xFF0A7AFF), Color(0xFF0052CC)))
                                        } else {
                                            Brush.linearGradient(listOf(c.quiet.copy(alpha = 0.55f), c.quiet.copy(alpha = 0.35f)))
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = sess?.username?.firstOrNull()?.uppercaseChar()?.toString() ?: "W",
                                    style = WispDesktopType.caption.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White,
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = sess?.username ?: "Wisp 账号",
                                    style = WispDesktopType.bodyStrong,
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    if (sess != null) {
                                        val dotCol = when (accountState.syncStatus) {
                                            DesktopSyncStatus.SYNCED -> c.success
                                            DesktopSyncStatus.SYNCING -> c.accent
                                            DesktopSyncStatus.ERROR -> c.red
                                            DesktopSyncStatus.IDLE -> c.quiet
                                        }
                                        Box(Modifier.size(5.5.dp).clip(CircleShape).background(dotCol))
                                    }
                                    val sub = when {
                                        sess == null -> "未登录"
                                        accountState.syncStatus == DesktopSyncStatus.SYNCING -> "同步中…"
                                        accountState.syncStatus == DesktopSyncStatus.ERROR -> "同步失败"
                                        accountState.syncStatus == DesktopSyncStatus.IDLE -> "尚未同步"
                                        else -> "已同步"
                                    }
                                    Text(sub, style = WispDesktopType.small, color = c.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }

                        // Bare Settings gear icon (NO box, NO border, NO square tile!)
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

                HairlineV()

                // Right Main Seamless Workspace
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    // Clean Top Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .padding(horizontal = 28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(activeTab.title, style = WispDesktopType.topbar, color = c.ink)
                        Spacer(Modifier.weight(1f))

                        // Quiet live status indicator on non-overview tabs (click to toggle start/stop cleanly)
                        if (activeTab != DesktopTab.OVERVIEW) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                        graph.controller.toggleStartStop()
                                    }
                                    .padding(end = 18.dp),
                            ) {
                                Box(
                                    Modifier.size(6.dp).clip(CircleShape)
                                        .background(if (runtime.isRunning) c.success else c.quiet),
                                )
                                val topText = when {
                                    !runtime.isRunning -> "未连接"
                                    activeTab == DesktopTab.ACTIVITY ->
                                        "↓ ${DesktopFormat.rateCompact(runtime.downBps)} · ↑ ${DesktopFormat.rateCompact(runtime.upBps)}"
                                    else -> "运行中"
                                }
                                Text(topText, style = WispDesktopType.caption, color = c.mid)
                            }
                        }

                        // Subtle theme toggle icon
                        val themeHover = remember { MutableInteractionSource() }
                        val themeHovered by themeHover.collectIsHoveredAsState()
                        Icon(
                            imageVector = if (c.dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                            contentDescription = "切换主题",
                            tint = if (themeHovered) c.ink else c.mid,
                            modifier = Modifier
                                .size(17.dp)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .hoverable(themeHover)
                                .clickable(interactionSource = themeHover, indication = null) {
                                    scope.launch {
                                        graph.settingsStore.update { it.copy(darkTheme = !c.dark) }
                                    }
                                },
                        )
                    }
                    HairlineH()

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
                AccountCloudDialog(graph, accountState) { showAccountDialog = false }
            }
            if (showSettingsDialog) {
                SettingsDialog(graph, settings, runtime) { showSettingsDialog = false }
            }
        }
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
    val bg by animateColorAsState(
        when {
            selected -> c.navActive
            hovered -> c.hover
            else -> Color.Transparent
        },
        tween(120),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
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
            color = if (selected) c.accent else c.mid,
            modifier = Modifier.weight(1f),
        )
        if (!count.isNullOrBlank()) {
            Text(
                text = count,
                style = WispDesktopType.caption,
                color = if (selected) c.accent.copy(alpha = 0.8f) else c.quiet,
            )
        }
    }
}

/** Generates a crisp 64x64 Cobalt Wisp squircle icon for the Windows system tray and titlebar. */
private fun createWispTrayIcon(): BufferedImage {
    val size = 64
    val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val g = img.createGraphics()
    g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
    g.paint = java.awt.GradientPaint(0f, 0f, java.awt.Color(0x4C, 0xA8, 0xFF), size.toFloat(), size.toFloat(), java.awt.Color(0x05, 0x47, 0xB3))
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
