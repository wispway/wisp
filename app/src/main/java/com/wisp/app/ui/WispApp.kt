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
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.DefaultProxyView
import com.wisp.app.feature.connections.ConnectionsLogsScreen
import com.wisp.app.feature.home.HomeImport
import com.wisp.app.feature.home.HomeScreen
import com.wisp.app.feature.profiles.ProfilesScreen
import com.wisp.app.feature.proxy.ProxyScreen
import com.wisp.app.feature.settings.SettingsScreen
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.launch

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
            runCatching { snackbar.showSnackbar(b) }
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

    Box(Modifier.fillMaxSize().background(LocalWispColors.current.paper)) {
        when (tab) {
            0 -> HomeScreen(
                graph = graph,
                state = state,
                config = config,
                summary = summary,
                settings = settings,
                onOpenProfiles = { tab = 1 },
                onOpenConnections = { tab = 3 },
                onOpenProxy = { tab = 2 },
                onOpenSettings = { tab = 4 },
                onPickDefault = {
                    val cfg = config
                    if (cfg != null) {
                        sheetController.open(
                            SheetSpec("default-proxy") { ctl ->
                                DefaultProxySheet(
                                    graph = graph,
                                    config = cfg,
                                    state = state,
                                    settings = settings,
                                    controller = ctl,
                                )
                            },
                        )
                    }
                },
                onImport = { kind ->
                    // Phase C wires scan / photo / URL / paste / file with confirmation sheets.
                    // Until then every entry opens the profiles tab where import lives.
                    if (kind == HomeImport.ADD) tab = 1 else tab = 1
                },
            )
            1 -> ProfilesScreen(
                graph = graph,
                index = index,
                state = state,
                onOpenHome = { tab = 0 },
            )
            2 -> ProxyScreen(
                graph = graph,
                config = config,
                state = state,
            )
            3 -> ConnectionsLogsScreen(graph = graph, state = state)
            4 -> SettingsScreen(
                graph = graph,
                settings = settings,
                state = state,
                onOpenProxy = { tab = 2 },
            )
        }

        // Floating glass capsule tab bar (docs/preview/style.css .tabs).
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            BottomBar(tab = tab, onSelect = { tab = it })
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

/** Quick picker for the active profile's default proxy: automatic group + direct node members. */
@Composable
private fun DefaultProxySheet(
    graph: AppGraph,
    config: WispConfig,
    state: RunState,
    settings: AppSettings,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val speed by graph.speedTester.results.collectAsStateWithLifecycle()
    val live = state.phase == ConnPhase.CONNECTED
    val view: DefaultProxyView = remember(config, state.groups, settings.savedSelections) {
        DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
    }
    val scope = rememberCoroutineScope()
    // When the picker is open while connected, tapping a row tests it if it's a node? No: the row selects,
    // latency is shown as a plain value; measuring lives on the proxy page and the home row.
    SheetHeader(title = "默认代理", controller = controller)
    SheetPanel {
        val nodes = config.nodes.associateBy { it.id }
        view.choices.forEachIndexed { i, choice ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            val checked = view.selectedId == choice.id
            val delayText = when {
                !live -> null
                choice.isAuto -> null
                else -> {
                    val d = latencyFor(state, speed, choice.id)
                    val s = speed[choice.id]
                    when {
                        s is com.wisp.app.data.SpeedState.Testing -> "测速中"
                        d != null && d > 0 -> "$d ms"
                        s is com.wisp.app.data.SpeedState.Failed -> "失败"
                        else -> "测速"
                    }
                }
            }
            SheetRow(
                title = choice.name,
                subtitle = if (choice.isAuto) "自动优选延迟最低的节点" else nodes[choice.id]?.let { nodeProtocolLabel(it) },
                checked = checked,
                onClick = {
                    if (!checked) {
                        scope.launch { graph.controller.selectGroupMember(view.groupId, choice.id) }
                    }
                    controller.close()
                },
                trailing = {
                    if (delayText != null) {
                        val isMeasure = delayText == "测速"
                        Text(
                            delayText,
                            style = WispType.value,
                            color = if (isMeasure) c.accent else if (delayText == "失败") c.warn else c.mid,
                            fontWeight = if (isMeasure) FontWeight.Medium else FontWeight.Normal,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                },
            )
        }
    }
}
