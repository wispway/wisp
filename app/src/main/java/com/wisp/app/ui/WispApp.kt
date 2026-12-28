package com.wisp.app.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.wisp.app.BuildConfig
import com.wisp.app.data.AppSettings
import com.wisp.app.feature.account.AppWelcomeKind
import com.wisp.app.feature.account.WelcomeVeilOverlay
import com.wisp.app.feature.account.initialWelcomeKind
import com.wisp.app.feature.connections.AppInspectorSheet
import com.wisp.app.feature.connections.AppRoutingSheet
import com.wisp.app.feature.connections.ConnectionsLogsScreen
import com.wisp.app.feature.connections.FlowSheet
import com.wisp.app.feature.home.HomeImport
import com.wisp.app.feature.home.HomeScreen
import com.wisp.app.feature.profiles.ImportKind
import com.wisp.app.feature.profiles.ProfilesScreen
import com.wisp.app.feature.proxy.CustomGroupEditorSheet
import com.wisp.app.feature.proxy.DefaultProxyPicker
import com.wisp.app.feature.proxy.NodeDiagnosticsSheet
import com.wisp.app.feature.proxy.PersonalRuleSheet
import com.wisp.app.feature.proxy.ProxyChainEditorSheet
import com.wisp.app.feature.proxy.ProxyScreen
import com.wisp.app.feature.routing.RoutingScreen
import com.wisp.app.feature.settings.SettingsScreen
import com.wisp.app.feature.settings.SiteDiagnosisSheet
import com.wisp.core.model.Node
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class NavTab(val label: String, val outline: ImageVector, val solid: ImageVector)

private val tabs = listOf(
    NavTab("概览", WispIcons.HomeOutline, WispIcons.Home),
    NavTab("代理", WispIcons.NodesOutline, WispIcons.Nodes),
    NavTab("分流", WispIcons.RoutingOutline, WispIcons.RoutingSolid),
    NavTab("活动", WispIcons.PulseOutline, WispIcons.Pulse),
)

@Composable
fun WispApp(graph: AppGraph) {
    val context = LocalContext.current
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val loadedSettings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = null)
    val settings = loadedSettings ?: AppSettings()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val config by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var proxySection by rememberSaveable { mutableIntStateOf(0) }
    var activitySection by rememberSaveable { mutableIntStateOf(0) }
    var pendingImport by remember { mutableStateOf<ImportKind?>(null) }

    val profileScope = rememberCoroutineScope()
    val profileBusy = remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    var lastErrorTitle by remember { mutableStateOf<String?>(null) }

    val sheetStack = remember { mutableStateListOf<SheetSpec>() }
    val sheetController = remember { SheetController(sheetStack, {}) }
    val navigator = remember { RouteNavigator() }
    val saveableStateHolder = rememberSaveableStateHolder()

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
    LaunchedEffect(state.error, tab, navigator.isInSubRoute) {
        val e = state.error
        if (e == null) {
            lastErrorTitle = null
            return@LaunchedEffect
        }
        if (tab == 0 && !navigator.isInSubRoute) return@LaunchedEffect
        val key = e.code + "|" + e.title
        if (key != lastErrorTitle) {
            lastErrorTitle = key
            runCatching { snackbar.showSnackbar("${e.title}：${e.hint}") }
        }
    }

    val summary = index.profiles.firstOrNull { it.id == index.currentId }
    val externalImport by com.wisp.app.feature.profiles.IncomingImportBus.pending.collectAsStateWithLifecycle()
    val shortcutCmd by com.wisp.app.shortcut.ShortcutCommandBus.pending.collectAsStateWithLifecycle()

    LaunchedEffect(externalImport?.id) {
        if (externalImport != null) {
            sheetController.closeToPage()
            navigator.push(AppRoute.Profiles())
        }
    }
    LaunchedEffect(shortcutCmd?.id) {
        val cmd = shortcutCmd ?: return@LaunchedEffect
        graph.ready.await()
        if (com.wisp.app.shortcut.ShortcutCommandBus.pending.value?.id != cmd.id) return@LaunchedEffect
        val cfg = graph.repository.currentConfig.value
        sheetController.closeToPage()
        if (cfg == null) {
            navigator.push(AppRoute.Profiles())
            com.wisp.app.shortcut.ShortcutCommandBus.consume(cmd.id)
            return@LaunchedEffect
        }
        when (cmd.action) {
            com.wisp.app.shortcut.ShortcutCommandBus.ACTION_QUICK_NODES -> {
                sheetController.open(
                    SheetSpec("default-proxy") { ctl ->
                        DefaultProxyPicker(graph, cfg.id, controller = ctl)
                    },
                )
            }
            com.wisp.app.shortcut.ShortcutCommandBus.ACTION_SPEEDTEST -> {
                navigator.popToRoot()
                tab = 0
                graph.connectivityTester.testAll()
            }
            com.wisp.app.shortcut.ShortcutCommandBus.ACTION_CONNECT_WITH_CONSENT -> {
                navigator.popToRoot()
                tab = 0
                if (graph.controller.state.value.phase == com.wisp.app.service.ConnPhase.DISCONNECTED) {
                    graph.controller.toggleConnection()
                }
            }
        }
        com.wisp.app.shortcut.ShortcutCommandBus.consume(cmd.id)
    }

    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val appStrings = remember(settings.language, locale) { appStringsFor(settings.language, locale) }
    CompositionLocalProvider(LocalRouteNavigator provides navigator, LocalAppStrings provides appStrings) {
        AppLaunchHost(graph, loadedSettings) {
            val accountStateForProfile by graph.accountStore.state.collectAsStateWithLifecycle()
            LaunchedEffect(accountStateForProfile.session?.accountId) {
                if (accountStateForProfile.isSignedIn && accountStateForProfile.session?.avatarUrl.isNullOrBlank()) {
                    graph.cloudService.refreshProfile()
                }
            }
            LaunchedEffect(graph) {
                com.wisp.app.service.cloud.AndroidOAuthBus.pending.collect { cb ->
                    val message = when {
                        !cb.error.isNullOrBlank() -> com.wisp.app.service.cloud.AndroidOAuthBus.friendlyErrorMessage(cb.error)
                        cb.code == null -> "第三方登录授权未完成"
                        else -> when (val res = graph.cloudService.exchangeOAuthCode(cb.code, cb.codeVerifier, cb.redirectUri, cb.sessionEpoch)) {
                            is com.wisp.app.service.cloud.CloudResult.Success -> "已通过第三方账号登录"
                            is com.wisp.app.service.cloud.CloudResult.Error -> res.message
                            is com.wisp.app.service.cloud.CloudResult.Unavailable -> res.message
                        }
                    }
                    snackbar.showSnackbar(message)
                }
            }
            BackHandler(enabled = navigator.isInSubRoute && sheetStack.isEmpty()) {
                navigator.pop()
            }
            val c = LocalWispColors.current
            // Structural column: page content is strictly clipped ABOVE the solid docked bottom bar (zero bleed/overlap).
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    CompositionLocalProvider(LocalHasDockedBottomBar provides true) {
                        saveableStateHolder.SaveableStateProvider(key = "wisp-tab-$tab") {
                            when (tab) {
                                0 -> HomeScreen(
                                    graph = graph,
                                    state = state,
                                    config = config,
                                    summary = summary,
                                    settings = settings,
                                    sheets = sheetController,
                                    onOpenProfiles = { kind ->
                                        if (kind != null) pendingImport = kind
                                        navigator.push(AppRoute.Profiles(pendingImport = kind))
                                    },
                                    onOpenSettings = { navigator.push(AppRoute.Settings) },
                                    onOpenConnections = { sec ->
                                        activitySection = sec
                                        tab = 3
                                    },
                                    onOpenProxy = { showGroups ->
                                        proxySection = if (showGroups) 0 else 1
                                        tab = 1
                                    },
                                    onPickDefault = {
                                        val cfg = config
                                        if (cfg != null) {
                                            sheetController.open(
                                                SheetSpec("default-proxy") { ctl ->
                                                    DefaultProxyPicker(
                                                        graph = graph,
                                                        profileId = cfg.id,
                                                        controller = ctl,
                                                    )
                                                },
                                            )
                                        }
                                    },
                                    onImport = { kind ->
                                        val mapped = when (kind) {
                                            HomeImport.SCAN -> ImportKind.SCAN
                                            HomeImport.PHOTO -> ImportKind.PHOTO
                                            HomeImport.URL -> ImportKind.URL
                                            HomeImport.PASTE -> ImportKind.PASTE
                                            HomeImport.FILE -> ImportKind.FILE
                                            HomeImport.ADD -> ImportKind.ADD
                                        }
                                        pendingImport = mapped
                                        navigator.push(AppRoute.Profiles(pendingImport = mapped))
                                    },
                                )
                                1 -> ProxyScreen(
                                    graph = graph,
                                    config = config,
                                    state = state,
                                    sheets = sheetController,
                                    section = proxySection,
                                    onSectionChange = { proxySection = it },
                                )
                                2 -> RoutingScreen(
                                    graph = graph,
                                    config = config,
                                    state = state,
                                    settings = settings,
                                    sheets = sheetController,
                                )
                                else -> ConnectionsLogsScreen(
                                    graph = graph,
                                    state = state,
                                    sheets = sheetController,
                                    topSection = activitySection,
                                    onSelectTopSection = { activitySection = it },
                                )
                            }
                        }
                    }
                }

                // Pure 4-tab solid docked navigation bar (zero content bleed, zero cramped action button).
                DockedBottomBar(
                    tab = tab,
                    onSelect = { next -> tab = next },
                )
            }

            // Full-screen pushed routes overlay (Settings, Profiles, Heavy Editors, Diagnostics).
            val anims = LocalWispAnimationsEnabled.current
            AnimatedContent(
                targetState = navigator.current,
                contentKey = { it?.routeKey ?: "root-none" },
                transitionSpec = {
                    if (!anims) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else if (targetState != null && initialState == null) {
                        (slideInHorizontally(tween(220)) { it / 7 } + fadeIn(tween(180))) togetherWith
                            ExitTransition.None
                    } else if (targetState == null && initialState != null) {
                        EnterTransition.None togetherWith
                            (slideOutHorizontally(tween(190)) { it / 7 } + fadeOut(tween(150)))
                    } else {
                        (slideInHorizontally(tween(200)) { it / 10 } + fadeIn(tween(170))) togetherWith
                            (slideOutHorizontally(tween(160)) { -it / 12 } + fadeOut(tween(130)))
                    }
                },
                label = "appRouteOverlay",
            ) { route ->
                if (route != null) {
                    val routeSheetController = remember(route.routeKey) {
                        SheetController(sheetStack, {}, onCloseWhenEmpty = { navigator.pop() })
                    }
                    when (route) {
                        AppRoute.Settings -> SettingsScreen(
                            graph = graph,
                            settings = settings,
                            state = state,
                            sheets = sheetController,
                            onBack = { navigator.pop() },
                        )
                        is AppRoute.Profiles -> ProfilesScreen(
                            graph = graph,
                            index = index,
                            state = state,
                            sheets = sheetController,
                            scope = profileScope,
                            busyState = profileBusy,
                            pendingImport = pendingImport,
                            onPendingImportConsumed = { pendingImport = null },
                            onOpenHome = {
                                navigator.popToRoot()
                                tab = 0
                            },
                            onBack = { navigator.pop() },
                            externalImport = externalImport,
                            onExternalImportConsumed = { id ->
                                com.wisp.app.feature.profiles.IncomingImportBus.consume(id)
                            },
                        )
                        is AppRoute.CustomGroupEditor -> {
                            val host = config
                            if (host == null) {
                                LaunchedEffect(route.routeKey) { navigator.pop() }
                            } else {
                                val existing = route.groupId?.let { id ->
                                    policyState.customGroups.firstOrNull { it.id == id }
                                }
                                WispFullScreenRouteSurface(onBack = { navigator.pop() }) {
                                    CustomGroupEditorSheet(
                                        graph = graph,
                                        hostConfig = host,
                                        existing = existing,
                                        controller = routeSheetController,
                                    )
                                }
                            }
                        }
                        is AppRoute.ProxyChainEditor -> {
                            val host = config
                            if (host == null) {
                                LaunchedEffect(route.routeKey) { navigator.pop() }
                            } else {
                                val existing = route.chainId?.let { id ->
                                    policyState.proxyChains.firstOrNull { it.id == id }
                                }
                                WispFullScreenRouteSurface(onBack = { navigator.pop() }) {
                                    ProxyChainEditorSheet(
                                        graph = graph,
                                        hostConfig = host,
                                        existing = existing,
                                        controller = routeSheetController,
                                    )
                                }
                            }
                        }
                        is AppRoute.NodeDiagnostics -> {
                            var targetNode by remember(route.profileId, route.nodeId, config) {
                                mutableStateOf(
                                    config?.takeIf { it.id == route.profileId }?.nodes?.firstOrNull { it.id == route.nodeId },
                                )
                            }
                            var loaded by remember(route.profileId, route.nodeId) { mutableStateOf(targetNode != null) }
                            LaunchedEffect(route.profileId, route.nodeId) {
                                if (targetNode == null) {
                                    val cfg = withContext(Dispatchers.IO) { graph.repository.loadProfile(route.profileId)?.config }
                                    targetNode = cfg?.nodes?.firstOrNull { it.id == route.nodeId }
                                    loaded = true
                                }
                            }
                            WispFullScreenRouteSurface(onBack = { navigator.pop() }) {
                                val n: Node? = targetNode
                                if (n != null) {
                                    NodeDiagnosticsSheet(
                                        graph = graph,
                                        profileId = route.profileId,
                                        node = n,
                                        outboundTag = n.id,
                                        controller = routeSheetController,
                                    )
                                } else {
                                    SheetHeader(title = "节点综合检测", controller = routeSheetController)
                                    SheetPanel {
                                        SheetRow(title = if (loaded) "节点已不存在" else "正在读取节点…")
                                    }
                                }
                            }
                        }
                        is AppRoute.SiteDiagnosis -> {
                            val hostCfg = config?.takeIf { it.id == route.profileId }
                            WispFullScreenRouteSurface(onBack = { navigator.pop() }) {
                                SiteDiagnosisSheet(
                                    graph = graph,
                                    profileId = route.profileId,
                                    initialHost = route.initialHost,
                                    appPackage = route.appPackage,
                                    controller = routeSheetController,
                                    onSwitchNode = if ((hostCfg?.nodes?.size ?: 0) > 1) {
                                        {
                                            sheetController.open(SheetSpec("default-proxy") { pickCtl ->
                                                DefaultProxyPicker(graph, route.profileId, pickCtl)
                                            })
                                        }
                                    } else null,
                                )
                            }
                        }
                        is AppRoute.AppInspector -> {
                            val activePid = state.runningProfileId ?: index.currentId
                            val rawCfg = config?.takeIf { it.id == state.runningProfileId }
                            val effCfg = remember(rawCfg, state.activeAttachedNodes, state.activeCustomGroups, state.activeProxyChains) {
                                rawCfg?.let {
                                    com.wisp.core.policy.ProxyChainResolver.injectOutbounds(
                                        com.wisp.core.policy.CustomGroupResolver.injectOutbounds(
                                            com.wisp.core.policy.AttachedNodeResolver.injectOutbounds(it, state.activeAttachedNodes),
                                            state.activeCustomGroups,
                                        ),
                                        state.activeProxyChains,
                                    )
                                }
                            }
                            WispFullScreenRouteSurface(onBack = { navigator.pop() }) {
                                AppInspectorSheet(
                                    graph = graph,
                                    controller = routeSheetController,
                                    initialPackageName = route.initialPackage,
                                    onOpenFlow = { conn ->
                                        sheetController.open(SheetSpec("flow-${conn.id}") { ctl ->
                                            FlowSheet(
                                                graph = graph,
                                                config = effCfg,
                                                conn = conn,
                                                controller = ctl,
                                                onFilterApp = {
                                                    ctl.close()
                                                    navigator.pop()
                                                    activitySection = 0
                                                    tab = 3
                                                },
                                                onOpenApp = { pkg ->
                                                    ctl.open(SheetSpec("app-$pkg") { appCtl ->
                                                        AppRoutingSheet(
                                                            graph = graph,
                                                            packageName = pkg,
                                                            sourceId = activePid,
                                                            controller = appCtl,
                                                            onOpenFlow = {},
                                                        )
                                                    })
                                                },
                                            )
                                        })
                                    },
                                    onOpenFullAppRouting = { targetPkg ->
                                        sheetController.open(SheetSpec("app-$targetPkg") { appCtl ->
                                            AppRoutingSheet(
                                                graph = graph,
                                                packageName = targetPkg,
                                                sourceId = activePid,
                                                controller = appCtl,
                                                onOpenFlow = {},
                                            )
                                        })
                                    },
                                )
                            }
                        }
                        is AppRoute.RuleEditor -> {
                            val hostCfg = config?.takeIf { it.id == route.profileId }
                            if (hostCfg == null) {
                                LaunchedEffect(route.routeKey) { navigator.pop() }
                            } else {
                                WispFullScreenRouteSurface(onBack = { navigator.pop() }) {
                                    PersonalRuleSheet(
                                        graph = graph,
                                        profileId = route.profileId,
                                        config = hostCfg,
                                        controller = routeSheetController,
                                        existingId = route.ruleId,
                                        existingScope = route.initialScope,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            SnackbarHost(
                hostState = snackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(
                        start = 20.dp,
                        end = 20.dp,
                        bottom = if (navigator.isInSubRoute) 24.dp else 84.dp,
                    ),
            ) { data ->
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
        }
    }
}

@Composable
private fun AppLaunchHost(
    graph: AppGraph,
    loadedSettings: AppSettings?,
    content: @Composable BoxScope.() -> Unit,
) {
    var dismissedVersion by rememberSaveable { mutableStateOf<String?>(null) }
    var welcomeKind by remember(graph) { mutableStateOf<AppWelcomeKind?>(null) }
    var welcomeResolved by remember(graph) { mutableStateOf(false) }
    LaunchedEffect(graph, loadedSettings != null) {
        val loaded = loadedSettings ?: return@LaunchedEffect
        if (dismissedVersion != BuildConfig.VERSION_NAME) {
            welcomeKind = initialWelcomeKind(loaded.lastSeenWelcomeVersion, graph.accountReady) {
                graph.accountStore.current().isSignedIn
            }
        }
        welcomeResolved = true
    }

    Box(Modifier.fillMaxSize().background(LocalWispColors.current.paper)) {
        // The shell must not receive taps, focus or Back events through the veil.
        if (welcomeResolved && welcomeKind == null) content()

        AnimatedVisibility(
            visible = welcomeKind != null,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(260)),
        ) {
            // Retain the outgoing content until the fade completes, without accepting input.
            val activeKind = remember { welcomeKind } ?: return@AnimatedVisibility
            WelcomeVeilOverlay(
                kind = activeKind,
                graph = graph,
                exiting = welcomeKind == null,
                onFinish = {
                    if (welcomeKind != null) {
                        welcomeKind = null
                        dismissedVersion = BuildConfig.VERSION_NAME
                        graph.scope.launch {
                            try {
                                graph.settingsStore.setLastSeenWelcomeVersion(BuildConfig.VERSION_NAME)
                            } catch (_: java.io.IOException) {
                                // Stay dismissed for this activity; retry on the next cold launch.
                            }
                        }
                    }
                },
            )
        }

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

@Composable
private fun DockedBottomBar(
    tab: Int,
    onSelect: (Int) -> Unit,
) {
    val c = LocalWispColors.current
    val s = LocalAppStrings.current
    val indexAnim by animateFloatAsState(
        tab.coerceIn(0, tabs.lastIndex).toFloat(),
        animationSpec = wispSpringSpec(LocalWispAnimationsEnabled.current, stiffness = 580f, dampingRatio = 0.86f),
        label = "navLens",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.navSurface),
    ) {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.navBorder))
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .heightIn(min = 50.dp),
        ) {
            val cellWidth = maxWidth / tabs.size
            val pillShape = RoundedCornerShape(14.dp)
            Box(
                Modifier
                    .width(cellWidth)
                    .heightIn(min = 50.dp)
                    .graphicsLayer { translationX = indexAnim * size.width }
                    .padding(horizontal = 6.dp, vertical = 1.dp)
                    .clip(pillShape)
                    .background(if (c.dark) c.accent.copy(alpha = 0.16f) else c.focus),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                            .heightIn(min = 50.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                if (selected) t.solid else t.outline,
                                contentDescription = null,
                                tint = if (selected) c.accent else c.ink.copy(alpha = 0.56f),
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.height(2.dp))
                            val tabTitle = when (i) {
                                0 -> s.navOverview
                                1 -> s.navProxies
                                2 -> s.navRules
                                else -> s.navActivity
                            }
                            Text(
                                tabTitle,
                                style = WispType.nav,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) c.accent else c.ink.copy(alpha = 0.56f),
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
