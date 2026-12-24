package com.wisp.app

import android.app.Application
import android.util.Log
import com.wisp.app.corebridge.CoreBridge
import com.wisp.app.corebridge.KernelProbeTransport
import com.wisp.app.data.AndroidDiagnosticsIo
import com.wisp.app.data.ConnectionStore
import com.wisp.app.data.DiagnosticsRunner
import com.wisp.app.data.LogStore
import com.wisp.app.data.MaintenanceStore
import com.wisp.app.data.NodePrefsStore
import com.wisp.app.data.NodeProbe
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.ProfileRepository
import com.wisp.app.data.ProfileStore
import com.wisp.app.data.ResourceService
import com.wisp.app.data.SettingsStore
import com.wisp.app.data.SpeedTester
import com.wisp.app.data.UsageStore
import com.wisp.app.data.WispHttp
import com.wisp.app.service.AndroidAutoUpdateScheduler
import com.wisp.app.service.ConnectionNotification
import com.wisp.app.service.MaintenanceNotification
import com.wisp.app.service.RunController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppGraph(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val http = WispHttp()
    val settingsStore = SettingsStore(app)
    val groupStrategyStore = com.wisp.app.data.GroupStrategyStore(app)
    val policyStore = PolicyStore(app.filesDir)
    val temporaryRuleStore = com.wisp.app.data.TemporaryRuleStore(app.filesDir)
    val store = ProfileStore(app.filesDir)
    val maintenanceStore = MaintenanceStore(app.filesDir)
    val nodePrefs = NodePrefsStore(app.filesDir)
    val usageStore = UsageStore(app.filesDir)
    val resources = ResourceService(store, http)
    val bridge = CoreBridge(app)
    val logStore = LogStore()
    val connections = ConnectionStore()
    val probeTransport = KernelProbeTransport(bridge) { settingsStore.current().probeSecret.ifBlank { "wisp-local-probe" } }
    val nodeProbe = NodeProbe(probeTransport)
    val speedTester = SpeedTester(scope, nodeProbe)
    val diagnosticsRunner = DiagnosticsRunner(AndroidDiagnosticsIo(app, nodeProbe))
    val notifications = ConnectionNotification(app)
    val maintenanceNotifications = MaintenanceNotification(app)
    val autoUpdateScheduler = AndroidAutoUpdateScheduler(app)
    val repository = ProfileRepository(
        store = store,
        resources = resources,
        http = http,
        settingsStore = settingsStore,
        policyStore = policyStore,
        nodePrefs = nodePrefs,
        kernelCheck = { json -> bridge.checkConfig(json) },
        temporaryRuleStore = temporaryRuleStore,
    )
    val controller = RunController(
        app = app,
        scope = scope,
        repository = repository,
        bridge = bridge,
        settingsStore = settingsStore,
        logStore = logStore,
        connections = connections,
        speedTester = speedTester,
        notifications = notifications,
        maintenanceStore = maintenanceStore,
        nodePrefs = nodePrefs,
        autoUpdateScheduler = autoUpdateScheduler,
        maintenanceNotifications = maintenanceNotifications,
        usageStore = usageStore,
        networkEnv = com.wisp.app.service.network.AndroidNetworkEnvironment(app),
        nodeProbe = nodeProbe,
        groupStrategyStore = groupStrategyStore,
        temporaryRuleStore = temporaryRuleStore,
    )
    val ready = CompletableDeferred<Unit>()

    fun start() {
        notifications.createChannel()
        maintenanceNotifications.createChannel()
        controller.start()
        scope.launch(Dispatchers.IO) {
            try {
                runCatching { settingsStore.ensureProbeSecret() }
                runCatching { policyStore.initialize() }
                runCatching { temporaryRuleStore.initialize() }
                runCatching { maintenanceStore.initialize() }
                runCatching { nodePrefs.initialize() }
                runCatching { usageStore.initialize() }
                runCatching { bridge.ensureSetup() }
                    .onFailure { logStore.add(LogStore.LEVEL_WARN, "内核初始化失败：${it.message}") }
                repository.initialize()
                // Re-assert existing plans (replaces jobs after boot/app update; cancels disabled ones).
                maintenanceStore.state.value.auto.forEach { (id, prefs) ->
                    if (prefs.jobId != 0) runCatching { autoUpdateScheduler.schedule(id, prefs) }
                        .onFailure { logStore.add(LogStore.LEVEL_WARN, "自动更新计划恢复失败") }
                }
                runCatching { controller.evaluateAllReminders() }
            } catch (t: Throwable) {
                Log.w("Wisp", "init failed: ${t.javaClass.simpleName}")
                logStore.add(LogStore.LEVEL_ERROR, "启动初始化失败：${t.message ?: t.javaClass.simpleName}")
            } finally {
                ready.complete(Unit)
            }
        }
    }
}

class WispApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        graph.start()
    }
}
