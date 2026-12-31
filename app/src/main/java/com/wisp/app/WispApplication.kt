package com.wisp.app

import android.app.ActivityManager
import android.app.Application
import android.os.Build
import android.os.Process
import android.util.Log
import com.wisp.app.corebridge.CoreBridge
import com.wisp.app.corebridge.IsolatedProbeTransport
import com.wisp.app.corebridge.KernelProbeTransport
import com.wisp.app.data.AndroidDiagnosticsIo
import com.wisp.app.data.ConnectivityTester
import com.wisp.app.data.ConnectionStore
import com.wisp.app.data.buildProbeCatalog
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
import com.wisp.app.service.AndroidPauseScheduler
import com.wisp.app.service.ConnectionNotification
import com.wisp.app.service.MaintenanceNotification
import com.wisp.app.service.RunController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import com.wisp.core.sync.PolicyAutoSync
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable

class AppGraph(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val http = WispHttp()
    val settingsStore = SettingsStore(app)
    val groupStrategyStore = com.wisp.app.data.GroupStrategyStore(app)
    val accountStore = com.wisp.app.data.WispAccountStore(app.filesDir)
    private val autoSync = PolicyAutoSync(accountStore::current) { state ->
        state.sessionEpoch.takeIf { state.isSignedIn && state.session?.syncEnabled == true }
    }
    val policyStore = PolicyStore(app.filesDir, autoSync::onLocalEdit)
    val temporaryRuleStore = com.wisp.app.data.TemporaryRuleStore(app.filesDir)
    val store = ProfileStore(app.filesDir)
    val maintenanceStore = MaintenanceStore(app.filesDir)
    val nodePrefs = NodePrefsStore(app.filesDir, autoSync::onLocalEdit)
    val nodeQualityStore = com.wisp.app.data.NodeQualityStore(app.filesDir)
    val nodeTestStore = com.wisp.app.data.NodeTestStore(app.filesDir)
    val usageStore = UsageStore(app.filesDir)
    val appUsageStore = com.wisp.app.data.AppUsageStore(app.filesDir)
    val networkSceneStore = com.wisp.app.data.NetworkSceneStore(app.filesDir)
    val resources = ResourceService(store, http)
    val customRuleSetService = com.wisp.app.data.CustomRuleSetService(app.filesDir, http)
    val bridge = CoreBridge(app)
    val logStore = LogStore()
    val connections = ConnectionStore()
    val appLabels = com.wisp.app.data.AppLabelResolver(app)
    val probeTransport = KernelProbeTransport(bridge) { settingsStore.current().probeSecret.ifBlank { "wisp-local-probe" } }
    val nodeProbe = NodeProbe(probeTransport)
    val heroEgress = com.wisp.app.data.HeroEgressCache(nodeProbe)
    val nodeDiagnosticsEngine = com.wisp.app.data.NodeDiagnosticsEngine(
        probe = nodeProbe,
        transport = probeTransport,
        testStore = nodeTestStore,
        qualityStore = nodeQualityStore,
    )
    val speedTester = SpeedTester(scope, nodeProbe)
    val diagnosticsRunner = DiagnosticsRunner(AndroidDiagnosticsIo(app, nodeProbe))
    private val isolatedProbeTransport = IsolatedProbeTransport(app, scope)
    private val isolatedProbe = NodeProbe(isolatedProbeTransport)
    val notifications = ConnectionNotification(app)
    val maintenanceNotifications = MaintenanceNotification(app)
    val autoUpdateScheduler = AndroidAutoUpdateScheduler(app)
    val pauseScheduler = AndroidPauseScheduler(app)
    val repository = ProfileRepository(
        store = store,
        resources = resources,
        http = http,
        settingsStore = settingsStore,
        policyStore = policyStore,
        nodePrefs = nodePrefs,
        kernelCheck = { json -> bridge.checkConfig(json) },
        temporaryRuleStore = temporaryRuleStore,
        customRuleSetService = customRuleSetService,
        nodeTestStore = nodeTestStore,
        nodeQualityStore = nodeQualityStore,
    )
    val networkEnv = com.wisp.app.service.network.AndroidNetworkEnvironment(app)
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
        networkEnv = networkEnv,
        nodeProbe = nodeProbe,
        groupStrategyStore = groupStrategyStore,
        temporaryRuleStore = temporaryRuleStore,
        pauseScheduler = pauseScheduler,
        customRuleSetService = customRuleSetService,
        appUsageStore = appUsageStore,
        networkSceneStore = networkSceneStore,
        nodeQualityStore = nodeQualityStore,
        nodeTestStore = nodeTestStore,
    )
    val updater = com.wisp.app.data.AppUpdater(
        context = app,
        probeTransport = probeTransport,
        activeProxyNodeId = { controller.activeProxyForDiagnostics()?.nodeId },
    )
    val policyDataUpdater = com.wisp.app.data.PolicyDataUpdater(
        filesDir = app.filesDir,
        cloudManifestResolver = {
            cloudService.fetchPolicyBundleMeta()?.let { it.downloadUrl to it.sha256 }
        },
        probeTransport = probeTransport,
        activeProxyNodeId = { controller.activeProxyForDiagnostics()?.nodeId },
        onDataApplied = controller::applyPolicyData,
    )
    private suspend fun installedProfileNodes(): List<Pair<String, List<com.wisp.core.model.Node>>> = withContext(Dispatchers.IO) {
        repository.index.value.profiles.mapNotNull { summary ->
            repository.loadProfile(summary.id, applyPrefs = false)?.let { loaded -> summary.id to loaded.config.nodes }
        }
    }

    /** Compiles the active profile's sing-box JSON in memory for Expert Mode inspection. */
    suspend fun previewCompiledConfig(): Result<Pair<String, List<String>>> = withContext(Dispatchers.IO) {
        runCatching {
            val st = controller.state.value
            val id = st.runningProfileId ?: repository.index.value.currentId
                ?: error(com.wisp.app.ui.AppLang.tr("尚未导入配置", "No profile imported"))
            // A live session may have scene overrides, manual selections or pending changes.
            controller.compiledForDiagnostics(id)?.let { active ->
                return@runCatching active.configJson to active.warnings.map { "[${it.code}] ${it.message}" }.distinct()
            }
            val loaded = repository.loadProfile(id)
                ?: error(com.wisp.app.ui.AppLang.tr("无法读取当前配置", "Could not load active profile"))
            val settings = settingsStore.current()
            val mode = st.activeMode ?: st.mode
            val effective = com.wisp.app.data.SettingsResolver.effectiveSettings(
                config = loaded.config,
                settings = settings,
                dnsMappings = policyStore.current().dnsMappings,
            )
            val selections = settings.savedSelections[id].orEmpty()
            val compiled = repository.compileRuntime(
                config = loaded.config,
                manifest = loaded.manifest,
                mode = mode,
                settings = effective,
                selections = selections,
                slot = com.wisp.app.data.RuntimeSlot.FIRST,
            )
            val warns = compiled.warnings.map { "[${it.code}] ${it.message}" }.distinct()
            compiled.configJson to warns
        }
    }

    val cloudService = com.wisp.app.service.cloud.WispCloudService(
        accountStore = accountStore,
        policyStore = policyStore,
        sceneStore = networkSceneStore,
        probeTransport = probeTransport,
        activeProxyNodeId = { controller.activeProxyForDiagnostics()?.nodeId },
        vaultExportProvider = {
            com.wisp.core.model.WispJson.compact.encodeToString(
                com.wisp.core.sync.VaultPayload.serializer(),
                repository.exportVaultPayload(),
            )
        },
        vaultImportHandler = { importVaultEntries(it) },
        onLocalPolicySynced = {
            controller.reapplySettings()
        },
        favoriteSnapshotProvider = {
            nodePrefs.collectFavoriteSnapshot(installedProfileNodes())
        },
        applyFavoriteKeys = { activeKeys, expected, commit ->
            nodePrefs.applySyncedFavorites(installedProfileNodes(), activeKeys, expected, commit = commit)
        },
    )

    private val backupMutex = Mutex()

    private suspend fun importVaultEntries(entries: List<com.wisp.core.sync.VaultProfileEntry>, reportFailures: Boolean = false): Int {
        var imported = 0
        var failed = 0
        for (entry in entries) {
            if (entry.deleted) continue
            val existing = repository.index.value.profiles
            val urlNorm = entry.sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (existing.any { entry.matches(it.vaultId ?: it.id, it.sourceUrl) }) continue
            val ok = if (urlNorm != null) {
                val fetched = try {
                    http.fetchSubscriptionWithHeader(urlNorm)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (fetched != null && fetched.text.isNotBlank()) {
                    controller.importProfile(
                        vaultEntry = entry,
                        text = fetched.text,
                        name = entry.name,
                        sourceUrl = urlNorm,
                        userinfo = com.wisp.app.data.SubscriptionUserinfo.parse(fetched.userinfoHeader),
                        refreshUserinfo = true,
                        contentType = fetched.contentType,
                        headerAnnounce = fetched.announce,
                        headerWebUrl = fetched.webPageUrl,
                        suggestedIntervalHours = fetched.updateIntervalHours,
                    ).ok
                } else false
            } else if (!entry.rawContent.isNullOrBlank()) {
                controller.importProfile(text = entry.rawContent!!, name = entry.name, sourceUrl = null, vaultEntry = entry).ok
            } else false
            if (ok) imported++ else failed++
        }
        check(!reportFailures || failed == 0) { "规则已恢复，已导入 $imported 个配置，另有 $failed 个配置导入失败" }
        return imported
    }

    private suspend fun <T> backupOperation(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        ready.await()
        backupMutex.withLock {
            try {
                Result.success(block())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    suspend fun exportOfflineWispBackup(passphrase: String): Result<String> = backupOperation {
        val now = System.currentTimeMillis()
        val deviceId = accountStore.current().deviceId.ifBlank { "android-local" }
        val syncPayload = com.wisp.app.service.cloud.WispCloudService.buildLocalPayload(
            policyState = policyStore.current(),
            sceneState = networkSceneStore.current(),
            previous = null,
            deviceId = deviceId,
            nowMs = now,
            favoriteSnapshot = nodePrefs.collectFavoriteSnapshot(installedProfileNodes()),
        )
        val vault = repository.exportVaultPayload()
        val snapshot = com.wisp.core.sync.WispOfflineSnapshot(
            exportedAtMs = now,
            platform = "android",
            syncPayload = syncPayload,
            vault = vault,
        )
        com.wisp.core.sync.WispOfflineBackupCrypto.seal(snapshot, passphrase)
    }

    suspend fun importOfflineWispBackup(rawText: String, passphrase: String): Result<Int> = backupOperation {
        val snapshot = com.wisp.core.sync.WispOfflineBackupCrypto.open(rawText, passphrase).getOrThrow()
        require(!cloudService.hasUnknownSceneTrigger(snapshot.syncPayload)) { "备份包含不支持的网络场景" }
        val now = System.currentTimeMillis()
        val deviceId = accountStore.current().deviceId.ifBlank { "android-local" }
        val expectedPolicy = policyStore.current()
        val expectedScenes = networkSceneStore.current()
        val favorites = nodePrefs.collectFavoriteSnapshot(installedProfileNodes())
        val localPayload = com.wisp.app.service.cloud.WispCloudService.buildLocalPayload(
            policyState = expectedPolicy,
            sceneState = expectedScenes,
            previous = null,
            deviceId = deviceId,
            nowMs = now,
            favoriteSnapshot = favorites,
        )
        val merged = snapshot.mergePolicyInto(localPayload)
        val localVault = repository.exportVaultPayload()
        val mergedVault = com.wisp.core.sync.VaultMergeEngine.merge(localVault, snapshot.vault)
        currentCoroutineContext().ensureActive()
        // All reads and validation precede the first write. Like desktop, finish an
        // admitted restore even if navigation cancels the originating screen.
        withContext(NonCancellable) {
            check(
                com.wisp.app.service.cloud.WispCloudService.applyMergedPayload(
                    merged = merged,
                    policyStore = policyStore,
                    sceneStore = networkSceneStore,
                    expectedPolicy = expectedPolicy,
                    curSceneState = expectedScenes,
                    commit = {
                        nodePrefs.applySyncedFavorites(
                            installedProfileNodes(), merged.activeFavoriteKeys(), favorites, cloudCheckpoint = false,
                        )
                    },
                ),
            ) { com.wisp.app.ui.AppLang.tr("本地规则或收藏写入失败", "Could not save rules or favorites") }
            try {
                importVaultEntries(mergedVault.profiles, reportFailures = true)
            } finally {
                controller.reapplySettings()
            }
        }
    }

    val updateCoordinator = com.wisp.app.service.update.AppUpdateCoordinator(
        scope = scope,
        client = updater,
        prefs = object : com.wisp.app.service.update.UpdatePreferencePort {
            override suspend fun lastCheckedAtMs(): Long = settingsStore.current().lastUpdateCheckAtMs
            override suspend fun dismissedVersion(): String? = settingsStore.current().dismissedUpdateVersion
            override suspend fun recordCheckedAt(atMs: Long) { settingsStore.recordUpdateChecked(atMs) }
            override suspend fun setDismissedVersion(versionName: String) { settingsStore.dismissUpdateVersion(versionName) }
        },
    )
    /** Cross-profile manual connectivity test over the isolated `:probe` process (PRD §3.7 A). */
    val connectivityTester = ConnectivityTester(
        scope = scope,
        catalogProvider = {
            withContext(Dispatchers.IO) {
                val summaries = repository.index.value.profiles.toList()
                val configs = LinkedHashMap<String, com.wisp.core.model.WispConfig>()
                for (summary in summaries) {
                    val loaded = repository.loadProfile(summary.id)
                    if (loaded != null) configs[summary.id] = loaded.config
                }
                buildProbeCatalog(summaries, configs, System.currentTimeMillis(), settingsStore.current().savedSelections)
            }
        },
        probe = isolatedProbe,
        session = isolatedProbeTransport,
        addressChecker = { url -> http.checkSubscriptionAddress(url) },
        networkEnv = networkEnv,
        catalogChanges = merge(
            repository.index, nodePrefs.state,
            settingsStore.flow.map { it.savedSelections }.distinctUntilChanged(),
        ),
        onNodeMeasured = { profileId, nodeId, ok, latencyMs ->
            scope.launch { nodeQualityStore.record(profileId, nodeId, ok, latencyMs) }
        },
    )
    val orchestration = com.wisp.app.service.OrchestrationStateHolder(
        scope = scope,
        repository = repository,
        policyStore = policyStore,
        nodeTestStore = nodeTestStore,
        runState = controller.state,
    )
    // The launch form needs the persisted endpoint, not the later engine/profile setup.
    internal val accountReady = CompletableDeferred<Unit>()
    val ready = CompletableDeferred<Unit>()

    init {
        http.attachProxyTransport(probeTransport) { controller.activeProxyForDiagnostics()?.nodeId }
    }

    fun start() {
        notifications.createChannel()
        maintenanceNotifications.createChannel()
        controller.start()
        if (controller.state.value.isPaused) scope.launch {
            ready.await()
            controller.onPauseDeadlineReached()
        }
        scope.launch(Dispatchers.IO) {
            try {
                runCatching { settingsStore.ensureProbeSecret() }
                runCatching { policyStore.initialize() }
                runCatching { temporaryRuleStore.initialize() }
                runCatching { maintenanceStore.initialize() }
                runCatching { nodePrefs.initialize() }
                runCatching { nodeQualityStore.initialize() }
                runCatching { nodeTestStore.initialize() }
                runCatching { usageStore.initialize() }
                runCatching { appUsageStore.initialize() }
                val legacySettings = runCatching { settingsStore.current() }.getOrNull()
                if (legacySettings != null) {
                    com.wisp.app.ui.AppLang.isEnglish = com.wisp.app.ui.resolveAppLanguage(legacySettings.language) == com.wisp.app.data.AppSettings.LANG_EN
                }
                runCatching { networkSceneStore.initialize(legacySettings) }
                runCatching { accountStore.initialize() }
                accountReady.complete(Unit)
                runCatching { policyDataUpdater.initialize() }
                runCatching { bridge.ensureSetup() }
                    .onFailure { logStore.add(LogStore.LEVEL_WARN, "内核初始化失败：${it.message}") }
                repository.initialize()
                orchestration.start()
                repository.index.value.currentId?.let { policyStore.scopeLegacyServices(it) }
                runCatching { connectivityTester.start() }
                // Re-assert existing plans (replaces jobs after boot/app update; cancels disabled ones).
                maintenanceStore.state.value.auto.forEach { (id, prefs) ->
                    if (prefs.jobId != 0) runCatching { autoUpdateScheduler.schedule(id, prefs) }
                        .onFailure { logStore.add(LogStore.LEVEL_WARN, "自动更新计划恢复失败") }
                }
                runCatching { controller.evaluateAllReminders() }
                updateCoordinator.start(
                    vpnConnectedFlow = controller.state.map { it.phase == com.wisp.app.service.ConnPhase.CONNECTED },
                )
                runCatching {
                    com.wisp.app.service.schedulePolicyCheck(app, settingsStore.current().lastPolicyDataAutoCheckAtMs)
                }.onFailure { logStore.add(LogStore.LEVEL_WARN, "规则数据检查计划恢复失败") }
                // Silent debounced cloud auto-sync when signed in & sync enabled.
                scope.launch(Dispatchers.IO) {
                    autoSync.collect(5000L) { expected ->
                        if (cloudService.isServiceConfigured) cloudService.syncNow(expected = expected, automatic = true)
                    }
                }
            } catch (t: Throwable) {
                Log.w("Wisp", "init failed: ${t.javaClass.simpleName}")
                logStore.add(LogStore.LEVEL_ERROR, "启动初始化失败：${t.message ?: t.javaClass.simpleName}")
            } finally {
                accountReady.complete(Unit)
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
        // The isolated probe process must never construct AppGraph: it would call Libbox.setup
        // with the main command port/working dir and fight the VPN service's globals.
        if (isProbeProcess()) return
        graph = AppGraph(this)
        graph.start()
    }

    private fun isProbeProcess(): Boolean {
        val name = if (Build.VERSION.SDK_INT >= 28) {
            Application.getProcessName()
        } else {
            val am = getSystemService(ActivityManager::class.java)
            am?.runningAppProcesses?.firstOrNull { it.pid == Process.myPid() }?.processName
        }
        return name == "$packageName:probe"
    }
}
