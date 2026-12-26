package com.wisp.app.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.feature.connections.ConnectionsLogsScreen
import com.wisp.app.feature.home.HomeImport
import com.wisp.app.feature.home.HomeScreen
import com.wisp.app.feature.profiles.ProfilesScreen
import com.wisp.app.feature.proxy.ProxyScreen
import com.wisp.app.feature.settings.SettingsScreen
import com.wisp.app.ui.glass.LocalWispGlassState
import com.wisp.app.ui.glass.glassSource
import com.wisp.app.ui.glass.liquidGlass
import com.wisp.app.ui.glass.rememberLiquidGlassStyle
import com.wisp.app.ui.glass.rememberWispGlassState

private data class NavTab(val label: String, val outline: ImageVector, val solid: ImageVector)

private val tabs = listOf(
    NavTab("首页", WispIcons.HomeOutline, WispIcons.Home),
    NavTab("配置", WispIcons.FolderOutline, WispIcons.Folder),
    NavTab("代理", WispIcons.NodesOutline, WispIcons.Nodes),
    NavTab("连接", WispIcons.PulseOutline, WispIcons.Pulse),
    NavTab("设置", WispIcons.SettingsOutline, WispIcons.Settings),
)

@Composable
fun WispApp(graph: AppGraph) {
    val context = LocalContext.current
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val config by graph.repository.currentConfig.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var proxySection by rememberSaveable { mutableIntStateOf(0) }
    val profileScope = rememberCoroutineScope()
    val profileBusy = remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    var lastErrorTitle by remember { mutableStateOf<String?>(null) }

    val sheetStack = remember { mutableStateListOf<SheetSpec>() }
    val sheetController = remember { SheetController(sheetStack) {} }
    val glassState = rememberWispGlassState()

    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        graph.controller.onPermissionResult(result.resultCode == Activity.RESULT_OK)
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(graph) {
        graph.controller.permissionRequests.collect { intent ->
            runCatching { vpnLauncher.launch(intent) }
        }
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) runCatching { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
    LaunchedEffect(state.banner) {
        val b = state.banner
        if (!b.isNullOrBlank()) {
            try {
                snackbar.showSnackbar(b)
            } catch (_: kotlinx.coroutines.CancellationException) {
                return@LaunchedEffect
            }
            if (graph.controller.state.value.banner == b) graph.controller.clearBanner()
        }
    }
    LaunchedEffect(state.error, tab) {
        val e = state.error
        if (e == null) {
            lastErrorTitle = null
            return@LaunchedEffect
        }
        if (tab == 0) return@LaunchedEffect
        val key = e.code + "|" + e.title
        if (key != lastErrorTitle) {
            lastErrorTitle = key
            runCatching { snackbar.showSnackbar("${e.title}：${e.hint}") }
        }
    }

    val summary = index.profiles.firstOrNull { it.id == index.currentId }
    var pendingImport by remember { mutableStateOf<com.wisp.app.feature.profiles.ImportKind?>(null) }
    var hideBottomNav by remember { mutableStateOf(false) }
    LaunchedEffect(tab) {
        if (tab != 4) hideBottomNav = false
    }
    val externalImport by com.wisp.app.feature.profiles.IncomingImportBus.pending.collectAsStateWithLifecycle()
    val shortcutCmd by com.wisp.app.shortcut.ShortcutCommandBus.pending.collectAsStateWithLifecycle()

    LaunchedEffect(externalImport?.id) {
        if (externalImport != null) {
            tab = 1
        }
    }
    LaunchedEffect(shortcutCmd?.id) {
        val cmd = shortcutCmd ?: return@LaunchedEffect
        graph.ready.await()
        if (com.wisp.app.shortcut.ShortcutCommandBus.pending.value?.id != cmd.id) return@LaunchedEffect
        val cfg = graph.repository.currentConfig.value
        sheetController.closeToPage()
        if (cfg == null) {
            tab = 1
            com.wisp.app.shortcut.ShortcutCommandBus.consume(cmd.id)
            return@LaunchedEffect
        }
        when (cmd.action) {
            com.wisp.app.shortcut.ShortcutCommandBus.ACTION_QUICK_NODES -> {
                sheetController.open(
                    SheetSpec("default-proxy") { ctl ->
                        com.wisp.app.feature.proxy.DefaultProxyPicker(graph, cfg.id, controller = ctl)
                    },
                )
            }
            com.wisp.app.shortcut.ShortcutCommandBus.ACTION_SPEEDTEST -> {
                tab = 0
                graph.connectivityTester.testAll()
            }
            com.wisp.app.shortcut.ShortcutCommandBus.ACTION_CONNECT_WITH_CONSENT -> {
                tab = 0
                if (graph.controller.state.value.phase == com.wisp.app.service.ConnPhase.DISCONNECTED) {
                    graph.controller.toggleConnection()
                }
            }
        }
        com.wisp.app.shortcut.ShortcutCommandBus.consume(cmd.id)
    }

    CompositionLocalProvider(LocalWispGlassState provides glassState) {
        Box(Modifier.fillMaxSize().background(LocalWispColors.current.paper)) {
            // Real page background + scrolling content captured for the liquid glass layers above it.
            Box(Modifier.fillMaxSize().glassSource(glassState)) {
                when (tab) {
                    0 -> HomeScreen(
                        graph = graph,
                        state = state,
                        config = config,
                        summary = summary,
                        settings = settings,
                        sheets = sheetController,
                        onOpenProfiles = { tab = 1 },
                        onOpenConnections = { tab = 3 },
                        onOpenProxy = { groups -> proxySection = if (groups) 1 else 0; tab = 2 },
                        onPickDefault = {
                            val cfg = config
                            if (cfg != null) {
                                sheetController.open(
                                    SheetSpec("default-proxy") { ctl ->
                                        com.wisp.app.feature.proxy.DefaultProxyPicker(
                                            graph = graph,
                                            profileId = cfg.id,
                                            controller = ctl,
                                        )
                                    },
                                )
                            }
                        },
                        onImport = { kind ->
                            pendingImport = when (kind) {
                                HomeImport.SCAN -> com.wisp.app.feature.profiles.ImportKind.SCAN
                                HomeImport.PHOTO -> com.wisp.app.feature.profiles.ImportKind.PHOTO
                                HomeImport.URL -> com.wisp.app.feature.profiles.ImportKind.URL
                                HomeImport.PASTE -> com.wisp.app.feature.profiles.ImportKind.PASTE
                                HomeImport.FILE -> com.wisp.app.feature.profiles.ImportKind.FILE
                                HomeImport.ADD -> com.wisp.app.feature.profiles.ImportKind.ADD
                            }
                            tab = 1
                        },
                    )
                    1 -> ProfilesScreen(
                        graph = graph,
                        index = index,
                        state = state,
                        sheets = sheetController,
                        scope = profileScope,
                        busyState = profileBusy,
                        pendingImport = pendingImport,
                        onPendingImportConsumed = { pendingImport = null },
                        onOpenHome = { tab = 0 },
                        externalImport = externalImport,
                        onExternalImportConsumed = { id -> com.wisp.app.feature.profiles.IncomingImportBus.consume(id) },
                    )
                    2 -> ProxyScreen(
                        initialSection = proxySection,
                        graph = graph,
                        config = config,
                        state = state,
                        sheets = sheetController,
                    )
                    3 -> ConnectionsLogsScreen(graph = graph, state = state, sheets = sheetController)
                    4 -> SettingsScreen(
                        graph = graph,
                        settings = settings,
                        state = state,
                        sheets = sheetController,
                        onSubPageActive = { hideBottomNav = it },
                    )
                }
            }

            // Slim floating liquid glass navigation over real scrolling content (hidden on pushed detail pages).
            if (!hideBottomNav) Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
            ) {
                BottomBar(tab = tab, onSelect = {
                    if (it == 2 && tab != 2) proxySection = 0
                    tab = it
                })
            }

            SnackbarHost(
                hostState = snackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, bottom = 84.dp),
            ) { data ->
                val c = LocalWispColors.current
                Box(
                    Modifier
                        .widthIn(max = 320.dp)
                        .shadow(3.dp, RoundedCornerShape(16.dp))
                        .background(c.ink, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                ) {
                    Text(data.visuals.message, style = WispType.label, color = c.paper)
                }
            }

            SheetHost(sheetStack, sheetController)

            val updateState by graph.updateCoordinator.state.collectAsStateWithLifecycle()
            updateState.dialogRelease?.let { release ->
                com.wisp.app.feature.settings.AppUpdateDialog(
                    graph = graph,
                    release = release,
                    forceUpdate = updateState.forceDialog,
                    onDismiss = { graph.updateCoordinator.dismissDialog() },
                )
            }
        }
    }
}

@Composable
private fun BottomBar(tab: Int, onSelect: (Int) -> Unit) {
    val c = LocalWispColors.current
    val glassState = LocalWispGlassState.current
    val glassStyle = rememberLiquidGlassStyle()
    val shape = RoundedCornerShape(26.dp)
    val indexAnim by animateFloatAsState(
        tab.coerceIn(0, tabs.lastIndex).toFloat(),
        animationSpec = wispSpringSpec(LocalWispAnimationsEnabled.current, stiffness = 580f, dampingRatio = 0.85f),
        label = "navLens",
    )
    val shellModifier = if (glassState != null) {
        Modifier.liquidGlass(glassState, cornerRadius = 26.dp, style = glassStyle, blurRadius = 22.dp, refraction = 10.dp)
    } else {
        Modifier.background(c.glass, shape).border(0.65.dp, c.lip, shape)
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(10.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = 0.06f), spotColor = Color.Black.copy(alpha = 0.10f))
            .then(shellModifier)
            .border(0.55.dp, if (c.dark) c.lip else c.accent.copy(alpha = 0.08f), shape)
            .padding(3.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            val cellWidth = maxWidth / tabs.size
            val lensShape = RoundedCornerShape(23.dp)
            // Subtle floating glass lens catching top light without looking heavy.
            Box(
                Modifier
                    .width(cellWidth)
                    .heightIn(min = 48.dp)
                    .graphicsLayer { translationX = indexAnim * size.width }
                    .background(if (c.dark) c.accent.copy(alpha = 0.15f) else c.accent.copy(alpha = 0.085f), lensShape)
                    .border(0.5.dp, if (c.dark) Color.White.copy(alpha = 0.08f) else c.accent.copy(alpha = 0.10f), lensShape),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEachIndexed { i, t ->
                    val selected = tab == i
                    Pressable(
                        onClick = { if (!selected) onSelect(i) },
                        role = Role.Tab,
                        stateDescription = if (selected) "已选中" else "未选中",
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                if (selected) t.solid else t.outline,
                                contentDescription = null,
                                tint = if (selected) c.accent else c.ink.copy(alpha = 0.62f),
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.height(1.5.dp))
                            Text(
                                t.label,
                                style = WispType.nav,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) c.accent else c.ink.copy(alpha = 0.62f),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}
