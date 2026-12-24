package com.wisp.app

import android.app.Application
import android.util.Log
import com.wisp.app.corebridge.CoreBridge
import com.wisp.app.corebridge.KernelProbeTransport
import com.wisp.app.data.ConnectionStore
import com.wisp.app.data.LogStore
import com.wisp.app.data.NodeProbe
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.ProfileRepository
import com.wisp.app.data.ProfileStore
import com.wisp.app.data.ResourceService
import com.wisp.app.data.SettingsStore
import com.wisp.app.data.SpeedTester
import com.wisp.app.data.WispHttp
import com.wisp.app.service.ConnectionNotification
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
    val policyStore = PolicyStore(app.filesDir)
    val store = ProfileStore(app.filesDir)
    val resources = ResourceService(store, http)
    val bridge = CoreBridge(app)
    val logStore = LogStore()
    val connections = ConnectionStore()
    val probeTransport = KernelProbeTransport(bridge) { settingsStore.current().probeSecret.ifBlank { "wisp-local-probe" } }
    val nodeProbe = NodeProbe(probeTransport)
    val speedTester = SpeedTester(scope, nodeProbe)
    val notifications = ConnectionNotification(app)
    val repository = ProfileRepository(
        store = store,
        resources = resources,
        http = http,
        settingsStore = settingsStore,
        policyStore = policyStore,
        kernelCheck = { json -> bridge.checkConfig(json) },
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
    )
    val ready = CompletableDeferred<Unit>()

    fun start() {
        notifications.createChannel()
        controller.start()
        scope.launch(Dispatchers.IO) {
            try {
                runCatching { settingsStore.ensureProbeSecret() }
                runCatching { policyStore.initialize() }
                runCatching { bridge.ensureSetup() }
                    .onFailure { logStore.add(LogStore.LEVEL_WARN, "内核初始化失败：${it.message}") }
                repository.initialize()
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
