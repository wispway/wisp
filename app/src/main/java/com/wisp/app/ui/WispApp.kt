package com.wisp.app.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

private data class NavTab(val label: String, val icon: ImageVector)

private val tabs = listOf(
    NavTab("首页", WispIcons.Home),
    NavTab("配置", WispIcons.Folder),
    NavTab("代理", WispIcons.Nodes),
    NavTab("连接", WispIcons.Pulse),
    NavTab("设置", WispIcons.Settings),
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
    var lastBanner by remember { mutableStateOf<String?>(null) }
    var lastErrorTitle by remember { mutableStateOf<String?>(null) }

    // Sheet stack: every flow (default proxy picker, add profile, ...) is drawn by one host.
    val sheetStack = remember { mutableStateListOf<SheetSpec>() }
    val sheetController = remember { SheetController(sheetStack) {} }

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
        if (!b.isNullOrBlank() && b != lastBanner) {
            lastBanner = b
            try {
                snackbar.showSnackbar(b)
            } catch (_: kotlinx.coroutines.CancellationException) {
                return@LaunchedEffect
            }
            if (graph.controller.state.value.banner == b) graph.controller.clearBanner()
        }
    }
    // The home page already shows errors in place; other tabs rely on the snackbar.
    LaunchedEffect(state.error, tab) {
        val e = state.error ?: return@LaunchedEffect
        if (tab == 0) return@LaunchedEffect
        val key = e.code + "|" + e.title
        if (key != lastErrorTitle) {
            lastErrorTitle = key
            runCatching { snackbar.showSnackbar("${e.title}：${e.hint}") }
        }
    }

    val summary = index.profiles.firstOrNull { it.id == index.currentId }
    var pendingImport by remember { mutableStateOf<com.wisp.app.feature.profiles.ImportKind?>(null) }

    Box(Modifier.fillMaxSize().background(LocalWispColors.current.paper)) {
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
                                    config = cfg,
                                    state = state,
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
                onOpenProxy = { proxySection = 2; tab = 2 },
            )
        }

        // Fade the list into the navigation surface, not through the text of the tabs.
        val paper = LocalWispColors.current.paper
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(0f to paper.copy(alpha = 0f), 0.28f to paper))
                .navigationBarsPadding()
                .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 16.dp),
        ) {
            BottomBar(tab = tab, onSelect = {
                if (it == 2 && tab != 2) proxySection = 0
                tab = it
            })
        }

        // Custom snackbar drawn above the tab bar; no Material default colors.
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 96.dp),
        ) { data ->
            val c = LocalWispColors.current
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.ink)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                Text(data.visuals.message, style = WispType.label, color = c.paper)
            }
        }

        SheetHost(sheetStack, sheetController)
    }
}

@Composable
private fun BottomBar(tab: Int, onSelect: (Int) -> Unit) {
    val c = LocalWispColors.current
    val shape = RoundedCornerShape(36.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(elevation = 18.dp, shape = shape, clip = false, ambientColor = Color.Black.copy(alpha = 0.10f), spotColor = Color.Black.copy(alpha = 0.14f))
            .clip(shape)
            .background(c.glass)
            .border(1.dp, c.lip, shape)
            .padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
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
                    .heightIn(min = 56.dp)
                    .clip(RoundedCornerShape(30.dp))
                    .background(if (selected) c.focus else Color.Transparent),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        t.icon,
                        contentDescription = null,
                        tint = if (selected) c.accent else c.mark,
                        modifier = Modifier.size(25.dp),
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        t.label,
                        style = WispType.nav,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) c.accent else c.mark,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
