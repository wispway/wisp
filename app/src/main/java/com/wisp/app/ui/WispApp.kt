package com.wisp.app.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.feature.connections.ConnectionsLogsScreen
import com.wisp.app.feature.home.HomeScreen
import com.wisp.app.feature.profiles.ProfilesScreen
import com.wisp.app.feature.proxy.ProxyScreen
import com.wisp.app.feature.settings.SettingsScreen

private data class NavTab(val label: String, val icon: ImageVector)

private val tabs = listOf(
    NavTab("首页", Icons.Filled.Home),
    NavTab("配置", Icons.Filled.List),
    NavTab("代理", Icons.Filled.Share),
    NavTab("连接", Icons.Filled.PlayArrow),
    NavTab("设置", Icons.Filled.Settings),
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
    LaunchedEffect(state.error) {
        val e = state.error ?: return@LaunchedEffect
        if (e.title != lastErrorTitle) {
            lastErrorTitle = e.title
            runCatching { snackbar.showSnackbar("${e.title}：${e.hint}") }
        }
    }

    val summary = index.profiles.firstOrNull { it.id == index.currentId }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { inner ->
        val contentModifier = Modifier.padding(inner).consumeWindowInsets(inner)
        androidx.compose.foundation.layout.Box(modifier = contentModifier) {
            when (tab) {
                0 -> HomeScreen(
                    graph = graph,
                    state = state,
                    config = config,
                    summary = summary,
                    onOpenProfiles = { tab = 1 },
                    onOpenSettings = { tab = 4 },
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
        }
    }
}
