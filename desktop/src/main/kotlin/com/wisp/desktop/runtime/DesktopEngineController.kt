package com.wisp.desktop.runtime

import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.RuleTypes
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.TemporaryException
import com.wisp.core.policy.TemporaryRules
import com.wisp.core.sync.PolicyAutoSync
import com.wisp.core.sync.WispOfflineBackupEnvelope
import com.wisp.desktop.data.writeTextAtomic
import com.wisp.core.sync.VaultMergeEngine
import com.wisp.core.sync.WispOfflineBackupCrypto
import com.wisp.core.sync.WispOfflineSnapshot
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.data.DesktopAccountStore
import com.wisp.desktop.data.DesktopHttp
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.data.DesktopProfileMeta
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettingsStore
import com.wisp.desktop.data.DnsLogEntry
import com.wisp.desktop.data.EgressInfo
import com.wisp.desktop.data.EnginePhase
import com.wisp.desktop.data.LoadedDesktopProfile
import com.wisp.desktop.data.TrafficRankEntry
import com.wisp.desktop.data.TrafficSample
import com.wisp.desktop.data.windowsProcessName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Central desktop application container + reactive proxy runtime controller.
 */
class DesktopAppGraph(val paths: DesktopPaths = DesktopPaths(DesktopPaths.defaultRoot())) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settingsStore = DesktopSettingsStore(paths)
    val profileStore = DesktopProfileStore(
        paths = paths,
        localMixedPortProvider = { if (::controller.isInitialized) controller.runningMixedPort() else null },
    )
    internal val profileOperations = ProfileOperations(scope)
    val accountStore = DesktopAccountStore(paths)
    private val autoSync = PolicyAutoSync(accountStore::current) { state ->
        state.sessionEpoch.takeIf { state.isSignedIn && state.session?.syncEnabled == true }
    }
    val policyStore = DesktopPolicyStore(paths, autoSync::onLocalEdit)
    val systemProxy = WindowsSystemProxy(paths)
    val tunService = WindowsTunServiceClient(paths)
    val ruleSetManager = DesktopRuleSetManager(
        paths = paths,
        policyStore = policyStore,
        localMixedPortProvider = { if (::controller.isInitialized) controller.runningMixedPort() else null },
    )
    val processManager = SingBoxProcessManager(paths, tunService, ruleSetManager)
    lateinit var controller: DesktopEngineController
        private set
    lateinit var cloudService: DesktopCloudService
        private set
    lateinit var policyDataUpdater: DesktopPolicyDataUpdater
        private set

    // Both the sidebar and the dialog must respect in-flight imports, including their reload.
    // Own UI-only writes beyond the lifetime of a screen, without reloading the engine.
    // Read the current mode under the store lock so two rapid toggles cancel out.
    internal fun changeExpertMode(enabled: Boolean? = null): Deferred<Boolean?> = scope.async {
        var next = false
        val saved = settingsStore.update { current ->
            next = enabled ?: !current.expertMode
            current.copy(expertMode = next)
        }
        if (saved) next else null
    }

    internal fun toggleFavorite(key: String) = scope.async {
        policyStore.update { it.withFavoriteToggled(key) }
    }

    internal fun submitProfileEdit(edit: suspend () -> Boolean) =
        profileOperations.submit { controller.saveAndReload(edit).await() }

    private val lifecycleMutex = Mutex()
    @Volatile private var welcomeWrite: Job? = null

    // Shutdown (including the JVM hook) must not race store recovery or the elevated handoff.
    suspend fun initialize(elevatedHandoff: Boolean = false) = lifecycleMutex.withLock {
        if (!scope.isActive) throw kotlinx.coroutines.CancellationException("Desktop graph closed")
        initializeStores()
        if (elevatedHandoff && !settingsStore.update { it.copy(tunEnabled = true, systemProxy = false) }) {
            throw java.io.IOException("无法保存 TUN 设置")
        }
    }

    private suspend fun initializeStores() {
        val recovered = systemProxy.recoverIfNeeded()
        settingsStore.initialize()
        profileStore.initialize()
        policyStore.initialize()
        accountStore.initialize()

        controller = DesktopEngineController(
            scope = scope,
            settingsStore = settingsStore,
            profileStore = profileStore,
            policyStore = policyStore,
            systemProxy = systemProxy,
            processManager = processManager,
            tunService = tunService,
        )
        cloudService = DesktopCloudService(
            accountStore = accountStore,
            policyStore = policyStore,
            vaultExportProvider = { profileStore.exportVaultPayload() },
            vaultImportHandler = { entries -> profileOperations.whenIdle { profileStore.importVaultEntries(entries) } },
            onLocalPolicySynced = { controller.reloadIfRunning() },
            localMixedPortProvider = { controller.runningMixedPort() },
        )
        policyDataUpdater = DesktopPolicyDataUpdater(
            rootDir = paths.rootDir,
            cloudManifestResolver = {
                cloudService.fetchPolicyBundleMeta()?.let { it.downloadUrl to it.sha256 }
            },
            onDataApplied = { check(controller.reloadPolicyIfRunning()) },
            localMixedPortProvider = { controller.runningMixedPort() },
        )
        policyDataUpdater.initialize()
        controller.refreshBinaryStatus()
        if (!recovered) controller.reportProxyFailure()
        scope.launch {
            autoSync.collect(4500L) { expected ->
                if (cloudService.effectiveBaseUrl(expected) != null) cloudService.syncNow(expected = expected, automatic = true)
            }
        }
    }

    suspend fun exportSanitizedDiagnostics(targetFile: File, selfCheck: SelfCheckReport? = null): Result<File> = withContext(Dispatchers.IO) {
        val runtime = controller.state.value
        DesktopDiagnosticsExporter.exportZip(
            destination = targetFile,
            settings = settingsStore.current(),
            profiles = profileStore.current(),
            policy = policyStore.current(),
            runtime = runtime,
            logs = runtime.logs,
            selfCheck = selfCheck,
        )
    }

    suspend fun exportOfflineBackup(targetFile: File, passphrase: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val now = System.currentTimeMillis()
            val deviceId = accountStore.current().deviceId.ifBlank { "desktop-local" }
            val policy = policyStore.current()
            val syncPayload = DesktopCloudService.buildLocalPayload(policy, null, deviceId, now)
            val vault = profileStore.exportVaultPayload()
            val snapshot = WispOfflineSnapshot(
                exportedAtMs = now,
                platform = "windows",
                syncPayload = syncPayload,
                vault = vault,
            )
            val sealed = WispOfflineBackupCrypto.seal(snapshot, passphrase)
            writeTextAtomic(targetFile, sealed)
        }
    }

    suspend fun importOfflineBackup(sourceFile: File, passphrase: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            require(sourceFile.isFile) { "备份文件不存在" }
            val limit = WispOfflineBackupEnvelope.MAX_BACKUP_BYTES
            val bytes = sourceFile.inputStream().use { it.readNBytes(limit + 1) }
            require(bytes.size <= limit) { "备份文件过大" }
            val snapshot = WispOfflineBackupCrypto.open(bytes.toString(Charsets.UTF_8), passphrase).getOrThrow()
            // Once admitted, finish the merge and runtime reload even if Settings is dismissed.
            profileOperations.submitWhenIdle {
                val now = System.currentTimeMillis()
                val deviceId = accountStore.current().deviceId.ifBlank { "desktop-local" }
                val expectedPolicy = policyStore.current()
                val localPayload = DesktopCloudService.buildLocalPayload(expectedPolicy, null, deviceId, now)
                val merged = snapshot.mergePolicyInto(localPayload)
                val localVault = profileStore.exportVaultPayload()
                val mergedVault = VaultMergeEngine.merge(localVault, snapshot.vault)
                check(DesktopCloudService.applyMergedPayload(merged, policyStore, expectedPolicy)) { "本地规则写入失败" }
                try {
                    profileStore.importVaultEntries(mergedVault.profiles, reportFailures = true)
                } finally {
                    controller.reloadIfRunning()
                }
            }.await()
        }
    }

    // Hiding to tray disposes the window's composition, not this write.
    internal fun markWelcomeSeen() {
        welcomeWrite = scope.launch {
            settingsStore.update { it.copy(lastSeenWelcomeVersion = DesktopUpdateChecker.CURRENT_VERSION) }
        }
    }

    suspend fun shutdown() = lifecycleMutex.withLock {
        welcomeWrite?.join()
        scope.cancel()
        if (::controller.isInitialized) controller.shutdown()
    }

    fun shutdownBlocking() = runBlocking { shutdown() }
}

// No sample yet is different from a measured idle connection. The chart pads
// its own drawing window; do not put synthetic zeroes in the runtime history.
internal fun DesktopRuntimeState.withTrafficSample(sample: TrafficSample?): DesktopRuntimeState = copy(
    downBps = sample?.downBps ?: 0L,
    upBps = sample?.upBps ?: 0L,
    trafficHistory = if (sample == null) emptyList() else (trafficHistory + sample).takeLast(42),
)

internal fun DesktopRuntimeState.withoutConnectionHistory() = copy(
    recentHistory = emptyList(), processRanking = emptyList(), hostRanking = emptyList(),
    proxyBytes = 0L, directBytes = 0L, blockedCount = 0,
)

// Reserve only idle nodes. Once a result is published the same node may be
// retested, so cleanup must release only this run's still-pending reservations.
internal suspend fun MutableStateFlow<DesktopRuntimeState>.runNodeTests(
    nodeIds: List<String>,
    batch: Boolean,
    isCurrent: () -> Boolean,
    measure: suspend (String) -> Int,
) {
    val requested = nodeIds.toSet()
    var ids: Set<String>
    while (true) {
        val cur = value
        if (!cur.isRunning || !isCurrent() || (batch && cur.testingNodes)) return
        ids = requested - cur.testingNodeIds
        if (ids.isEmpty()) return
        val reserved = cur.copy(
            testingNodes = batch || cur.testingNodes,
            testingNodeIds = cur.testingNodeIds + ids,
            testProgress = if (batch) 0.04f else cur.testProgress,
        )
        if (compareAndSet(cur, reserved)) break
    }
    val pending = ids.toMutableSet()
    val sem = Semaphore(6)
    try {
        coroutineScope {
            ids.map { id ->
                async {
                    sem.withPermit {
                        if (!isCurrent()) return@withPermit
                        val delayMs = measure(id)
                        synchronized(pending) {
                            pending.remove(id)
                            update { cur ->
                                if (!isCurrent()) cur else cur.copy(
                                    nodeDelays = cur.nodeDelays + (id to delayMs),
                                    testingNodeIds = cur.testingNodeIds - id,
                                    testProgress = if (batch) {
                                        ((ids.size - pending.size).toFloat() / ids.size).coerceIn(0.05f, 1f)
                                    } else cur.testProgress,
                                )
                            }
                        }
                    }
                }
            }.awaitAll()
        }
    } finally {
        if (batch || pending.isNotEmpty()) update { cur ->
            if (!isCurrent()) cur else cur.copy(
                testingNodes = !batch && cur.testingNodes,
                testingNodeIds = cur.testingNodeIds - pending,
                testProgress = if (batch) 0f else cur.testProgress,
            )
        }
    }
}

class DesktopEngineController(
    private val scope: CoroutineScope,
    private val settingsStore: DesktopSettingsStore,
    private val profileStore: DesktopProfileStore,
    private val policyStore: DesktopPolicyStore,
    private val systemProxy: WindowsSystemProxy,
    private val processManager: SingBoxProcessManager,
    private val tunService: WindowsTunServiceClient? = null,
) {
    private val opMutex = Mutex()
    private val _state = MutableStateFlow(DesktopRuntimeState())
    val state: StateFlow<DesktopRuntimeState> = _state.asStateFlow()

    private var trafficJob: Job? = null
    private var pollJob: Job? = null
    private var failoverJob: Job? = null
    private var tempExpiryJob: Job? = null
    private var closed = false
    @Volatile private var generation = 0L
    @Volatile private var historyEpoch = 0L
    private var sessionToken: String = UUID.randomUUID().toString()
    private val tempRules = mutableListOf<TemporaryException>()
    private val nextDnsId = AtomicLong(1L)

    // Saved settings can already contain the next port while a reload is pending.
    internal fun runningMixedPort(): Int? = if (_state.value.isRunning) {
        processManager.current()?.takeIf { it.isAlive() }?.mixedPort
    } else null

    internal fun reportProxyFailure() {
        _state.update { it.copy(errorSequence = it.errorSequence + 1, lastError = "系统代理设置或恢复失败，请检查 Windows 代理设置") }
    }

    // Dialog/window jobs can disappear mid-reload. Once admitted, finish the transition
    // (including rollback) before allowing shutdown or another operation to proceed.
    private suspend fun transition(block: suspend () -> Unit) = withContext(Dispatchers.IO) {
        // Release the lock on IO, not on the Swing thread that may be waiting for shutdown.
        opMutex.withLock {
            if (!closed) withContext(NonCancellable) { block() }
        }
    }

    internal suspend fun shutdown() = transition {
        closed = true
        stopLocked()
    }

    fun refreshBinaryStatus() {
        val bin = processManager.findBinary(settingsStore.current().singBoxPath)
        _state.update { it.copy(singBoxFound = bin != null) }
        if (tunService != null) {
            scope.launch {
                val ready = tunService.isReady()
                _state.update { it.copy(tunServiceInstalled = ready) }
            }
        }
    }

    suspend fun refreshTunServiceStatus(): Boolean {
        val ready = tunService?.isReady() == true
        _state.update { it.copy(tunServiceInstalled = ready) }
        return ready
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList()) }
    }

    // Execute the action the user saw. A process exit while a tray menu is open
    // must not turn a pending Stop command into a new Start.
    internal fun setRunning(running: Boolean): Job = scope.launch {
        transition {
            if (_state.value.isRunning == running) return@transition
            if (running) startLocked() else stopLocked()
        }
    }

    suspend fun start(): Boolean {
        var started = false
        transition { started = startLocked() }
        return started
    }

    private suspend fun startLocked(): Boolean {
        val settings = settingsStore.current()
        if (settings.mode == ProxyMode.DIRECT) {
            stopLocked()
            return true
        }
        val active = profileStore.current().activeProfile
        if (active == null) {
            stopLocked("请先导入订阅或节点配置")
            return false
        }
        val attempt = ++generation
        val activeProfileId = active.meta.id
        if (!_state.value.isRunning) {
            sessionToken = UUID.randomUUID().toString()
        }
        val activeTempRules = pruneAndPublishTempRulesLocked(activeProfileId)
        stopObservers()
        _state.update { it.copy(phase = EnginePhase.STARTING, lastError = null, dnsLogs = emptyList()) }
        return try {
            val policy = policyStore.current()
            val session = processManager.start(
                profileId = active.meta.id,
                config = active.config,
                settings = settings,
                policyState = policy,
                selections = active.meta.selections,
                temporaryRules = activeTempRules,
                extraSourceConfigs = if (policy.needsRoutingSources) profileStore.loadAllConfigs() else emptyMap(),
                onLogLine = { line ->
                    val dnsEntry = parseDnsLogLine(line, nextDnsId.getAndIncrement(), System.currentTimeMillis())
                    _state.update { cur ->
                        if (attempt != generation) return@update cur
                        cur.copy(
                            logs = (cur.logs + line).takeLast(200),
                            dnsLogs = if (dnsEntry != null) (listOf(dnsEntry) + cur.dnsLogs).take(200) else cur.dnsLogs,
                        )
                    }
                },
                onUnexpectedExit = { code ->
                    scope.launch {
                        transition {
                            if (generation == attempt) stopLocked("内核异常退出（exit $code）")
                        }
                    }
                },
            ).getOrThrow()
            val applied = if (settings.systemProxy) {
                systemProxy.enable(settings.mixedPort, settings.systemProxyBypass)
            } else {
                systemProxy.disable()
            }
            check(applied) { "系统代理设置失败" }
            check(processManager.current() === session) { "内核启动后退出" }
            _state.update {
                it.withTrafficSample(null).copy(
                    phase = EnginePhase.RUNNING,
                    startedAtMs = System.currentTimeMillis(),
                    lastError = null,
                    singBoxVersion = session.version.removePrefix("sing-box "),
                    singBoxFound = true,
                    compileWarnings = session.compileResult.warnings.map { it.message }.distinct(),
                    egress = EgressInfo(), probes = DesktopRuntimeState.defaultProbes(),
                    connections = emptyList(), nodeDelays = emptyMap(),
                    testingNodes = false, testingNodeIds = emptySet(), testProgress = 0f,
                    recentHistory = emptyList(),
                    processRanking = emptyList(), hostRanking = emptyList(),
                    proxyBytes = 0, directBytes = 0, blockedCount = 0,
                    totalDownloadBytes = 0, totalUploadBytes = 0, coreMemoryBytes = 0,
                )
            }
            startObservers(session, active.meta)
            scope.launch {
                delay(600L)
                if (processManager.current() === session) {
                    refreshEgressInfo()
                    runConnectivityProbes()
                }
            }
            true
        } catch (err: Exception) {
            stopLocked(err.message ?: "启动失败")
            false
        }
    }

    suspend fun stop() = transition { stopLocked() }

    private suspend fun stopLocked(error: String? = null) {
        _state.update { it.copy(phase = EnginePhase.STOPPING) }
        val restored = runCatching { systemProxy.disable() }.getOrDefault(false)
        if (!processManager.stop()) {
            _state.update {
                it.copy(phase = EnginePhase.RUNNING, lastError = "无法停止内核，请重试", errorSequence = it.errorSequence + 1)
            }
            return
        }
        generation++
        tempRules.removeAll { it.expiresAtMs == null }
        val remainingTimed = pruneAndPublishTempRulesLocked(profileStore.current().activeProfileId)
        stopObservers()
        _state.update {
            it.copy(
                phase = if (error == null && restored) EnginePhase.STOPPED else EnginePhase.ERROR,
                startedAtMs = 0L,
                downBps = 0L,
                upBps = 0L,
                connections = emptyList(),
                coreMemoryBytes = 0L,
                compileWarnings = emptyList(),
                temporaryRules = remainingTimed,
                testingNodes = false, testingNodeIds = emptySet(), testProgress = 0f,
                egress = EgressInfo(), probes = DesktopRuntimeState.defaultProbes(),
                lastError = error,
                errorSequence = if (error == null) it.errorSequence else it.errorSequence + 1,
            )
        }
        if (!restored) reportProxyFailure()
    }

    suspend fun reloadIfRunning() { reloadPolicyIfRunning() }

    internal suspend fun reloadPolicyIfRunning(): Boolean {
        var ok = true
        transition {
            if (_state.value.isRunning) {
                if (profileStore.current().activeProfile == null) stopLocked() else ok = startLocked()
            } else {
                pruneAndPublishTempRulesLocked(profileStore.current().activeProfileId)
            }
        }
        return ok
    }

    fun setMode(mode: ProxyMode) {
        scope.launch {
            transition {
                if (settingsStore.update { it.copy(mode = mode) } && _state.value.isRunning) startLocked()
            }
        }
    }

    fun setSystemProxy(enabled: Boolean) {
        scope.launch { transition { setSystemProxyLocked(enabled) } }
    }

    private suspend fun setSystemProxyLocked(enabled: Boolean): Boolean {
        if (settingsStore.current().systemProxy != enabled &&
            !settingsStore.update { it.copy(systemProxy = enabled) }
        ) return false
        if (!_state.value.isRunning) return true
        val bypass = settingsStore.current().systemProxyBypass
        val ok = if (enabled) runningMixedPort()?.let { systemProxy.enable(it, bypass) } == true else systemProxy.disable()
        if (!ok) reportProxyFailure() else _state.update { it.copy(lastError = null) }
        return ok
    }

    fun setTunEnabled(enabled: Boolean) {
        scope.launch {
            transition {
                val updated = settingsStore.update { cur ->
                    if (enabled) cur.copy(tunEnabled = true, systemProxy = false)
                    else cur.copy(tunEnabled = false, systemProxy = true)
                }
                if (!updated) return@transition
                if (_state.value.isRunning) {
                    startLocked()
                }
            }
        }
    }

    // The report may predate a stop, mode change or TUN toggle. Revalidate and
    // finish the requested operation under the same lock before rechecking.
    internal suspend fun applySelfCheckFix(action: SelfCheckFixAction): Boolean {
        var ok = false
        transition {
            val s = settingsStore.current()
            ok = when (action) {
                SelfCheckFixAction.START_PROXY ->
                    s.mode != ProxyMode.DIRECT && !_state.value.isRunning && startLocked()
                SelfCheckFixAction.SWITCH_SMART_RULE ->
                    s.mode == ProxyMode.DIRECT &&
                        settingsStore.update { it.copy(mode = ProxyMode.RULE, routingScheme = Scheme.SMART) } &&
                        (!_state.value.isRunning || startLocked())
                SelfCheckFixAction.REPAIR_SYSTEM_PROXY ->
                    !s.tunEnabled && runningMixedPort() != null && setSystemProxyLocked(true)
                SelfCheckFixAction.DISABLE_CONFLICTING_SYSTEM_PROXY ->
                    s.tunEnabled && s.systemProxy && runningMixedPort() != null && setSystemProxyLocked(false)
                SelfCheckFixAction.NONE -> false
            }
        }
        return ok
    }

    fun selectNode(expected: DesktopProfileMeta, groupTag: String, targetTag: String) {
        scope.launch { transition { selectNodeLocked(expected, groupTag, targetTag) } }
    }

    private suspend fun selectNodeLocked(
        expected: DesktopProfileMeta,
        groupTag: String,
        targetTag: String,
        automatic: Boolean = false,
    ): Boolean {
        val active = profileStore.current().activeProfile ?: return false
        if (active.meta.id != expected.id || active.meta.configVersion != expected.configVersion) return false
        val group = active.config.groups.firstOrNull { it.id == groupTag } ?: return false
        if (group.type == GroupType.URL_TEST || targetTag !in group.members) return false
        if (!profileStore.updateSelection(active.meta.id, groupTag, targetTag, expected, automatic)) return false
        val sess = processManager.current() ?: return false
        if (!sess.apiClient.selectGroupProxy(groupTag, targetTag)) return startLocked()
        scope.launch {
            delay(350L)
            if (processManager.current() === sess) refreshEgressInfo()
        }
        return processManager.current() === sess
    }

    fun clearActivityStats() {
        scope.launch {
            opMutex.withLock {
                historyEpoch++
                _state.update {
                    it.withoutConnectionHistory().copy(dnsLogs = emptyList())
                }
            }
        }
    }

    fun closeConnection(id: String) {
        scope.launch {
            processManager.current()?.apiClient?.closeConnection(id)
        }
    }

    fun clearConnections() {
        scope.launch {
            transition {
                processManager.current()?.apiClient?.closeAllConnections()
                historyEpoch++
                _state.update {
                    it.withoutConnectionHistory().copy(connections = emptyList())
                }
            }
        }
    }

    // A tab or dialog can disappear while the store is writing. The application owns
    // the edit and its reload; the UI only waits for the result to update feedback.
    internal fun saveAndReload(save: suspend () -> Boolean): Deferred<Boolean> = scope.async {
        if (!save()) return@async false
        reloadIfRunning()
        true
    }

    internal fun updatePolicy(transform: (DesktopPolicyState) -> DesktopPolicyState) =
        saveAndReload { policyStore.update(transform) }

    fun addQuickDomainRule(domain: String, target: String): Deferred<Boolean> = saveAndReload {
        val clean = LocalNetworkOptions.host(domain) ?: return@saveAndReload false
        policyStore.update { cur ->
            val filtered = cur.global.personalRules.filterNot {
                it.type == RuleTypes.DOMAIN_SUFFIX && it.value.equals(clean, ignoreCase = true)
            }
            val nextRule = PersonalRule(
                id = "rule_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                type = RuleTypes.DOMAIN_SUFFIX,
                value = clean,
                target = target,
            )
            cur.copy(global = cur.global.copy(personalRules = listOf(nextRule) + filtered))
        }
    }

    fun addQuickProcessRule(processName: String, target: String): Deferred<Boolean> = saveAndReload {
        val clean = windowsProcessName(processName) ?: return@saveAndReload false
        if (!PolicyTargets.isGlobalAllowed(target)) return@saveAndReload false
        policyStore.update { cur ->
            val filtered = cur.global.appPolicies.filterKeys { !it.equals(clean, ignoreCase = true) }
            cur.copy(global = cur.global.copy(appPolicies = filtered + (clean to target)))
        }
    }

    private fun pruneAndPublishTempRulesLocked(profileId: String?, nowMs: Long = System.currentTimeMillis()): List<TemporaryException> {
        tempRules.removeAll { it.isExpired(nowMs) }
        val active = if (profileId.isNullOrBlank()) emptyList() else {
            TemporaryRules.activeFor(tempRules, profileId, sessionToken, nowMs)
        }
        _state.update { it.copy(temporaryRules = active) }
        scheduleNextTempExpiryLocked(active, nowMs)
        return active
    }

    private fun scheduleNextTempExpiryLocked(active: List<TemporaryException>, nowMs: Long) {
        tempExpiryJob?.cancel()
        tempExpiryJob = null
        if (closed) return
        // Other profiles are pruned on activation. Their timers must not restart this core.
        val earliest = active.mapNotNull { it.expiresAtMs }.minOrNull() ?: return
        val delayMs = (earliest - nowMs).coerceAtLeast(250L)
        tempExpiryJob = scope.launch {
            delay(delayMs)
            transition {
                val now = System.currentTimeMillis()
                val activeId = profileStore.current().activeProfileId
                val expired = active.any { it.profileId == activeId && it.isExpired(now) }
                pruneAndPublishTempRulesLocked(activeId, now)
                if (expired && _state.value.isRunning && settingsStore.current().mode == ProxyMode.RULE) {
                    startLocked()
                }
            }
        }
    }

    fun addTemporaryDomainRule(host: String, target: String, durationMinutes: Int): Deferred<Boolean> =
        addTemporaryRule(host, target, durationMinutes, isApp = false)

    fun addTemporaryProcessRule(processName: String, target: String, durationMinutes: Int): Deferred<Boolean> =
        addTemporaryRule(processName, target, durationMinutes, isApp = true)

    private fun addTemporaryRule(value: String, target: String, durationMinutes: Int, isApp: Boolean): Deferred<Boolean> {
        // Capture the profile at submission, not after a queued profile edit/reload.
        val activeId = profileStore.current().activeProfileId ?: return CompletableDeferred(false)
        return scope.async {
            var ok = false
            transition {
                if (profileStore.current().activeProfileId != activeId) return@transition
                val now = System.currentTimeMillis()
                val expiresAt = now + durationMinutes.coerceIn(1, 720) * 60_000L
                val id = "tmp_${UUID.randomUUID().toString().replace("-", "").take(10)}"
                val item = if (isApp) {
                    val clean = windowsProcessName(value) ?: return@transition
                    TemporaryRules.createForApp(id, activeId, clean, target, now, expiresAt, sessionToken)
                } else {
                    TemporaryRules.create(
                        id, activeId, value, target, now, expiresAt, sessionToken,
                        fakeIpInet4Range = settingsStore.current().fakeIpInet4Range,
                    )
                } ?: return@transition
                tempRules.removeAll {
                    it.profileId == activeId && it.isAppRule == isApp && it.value.equals(item.value, ignoreCase = true)
                }
                tempRules += item
                pruneAndPublishTempRulesLocked(activeId, now)
                ok = !_state.value.isRunning || startLocked()
            }
            ok
        }
    }

    fun revokeTemporaryRule(id: String): Deferred<Boolean> = scope.async {
        var ok = false
        transition {
            val activeId = profileStore.current().activeProfileId ?: return@transition
            val removed = tempRules.removeAll { it.id == id && it.profileId == activeId }
            if (!removed) return@transition
            pruneAndPublishTempRulesLocked(activeId)
            ok = if (_state.value.isRunning) startLocked() else true
        }
        ok
    }

    fun healAfterNetworkChange(reason: String) {
        val sess = processManager.current() ?: return
        scope.launch {
            delay(1200L)
            var healed = false
            transition {
                if (!_state.value.isRunning || !settingsStore.current().autoRecoverOnWake) return@transition
                if (processManager.current() !== sess || !sess.isAlive()) return@transition
                sess.apiClient.closeAllConnections()
                val s = settingsStore.current()
                if (s.systemProxy && !s.tunEnabled) {
                    val snap = DesktopUpdateChecker.readWindowsSystemProxy()
                    if (!WindowsSystemProxy.matches(snap, sess.mixedPort, s.systemProxyBypass)) {
                        if (runningMixedPort() == null) return@transition
                        if (!systemProxy.enable(sess.mixedPort, s.systemProxyBypass)) reportProxyFailure()
                    }
                }
                healed = true
            }
            if (!healed) return@launch
            delay(700L)
            if (processManager.current() === sess && _state.value.isRunning) {
                refreshEgressInfo()
                runConnectivityProbes()
            }
        }
    }

    fun updateSystemProxyBypass(customBypass: String): Deferred<Boolean> = scope.async {
        var ok = false
        transition {
            val trimmed = customBypass.trim()
            if (!WindowsSystemProxy.isValidCustomBypass(trimmed)) return@transition
            if (!settingsStore.update { it.copy(systemProxyBypass = trimmed) }) return@transition
            val s = settingsStore.current()
            if (_state.value.isRunning && s.systemProxy) {
                ok = runningMixedPort()?.let { systemProxy.enable(it, trimmed) } == true
                if (!ok) reportProxyFailure() else _state.update { it.copy(lastError = null) }
            } else {
                ok = true
            }
        }
        ok
    }

    private fun currentProbeUrl(): String =
        settingsStore.current().probeUrl.trim().takeIf { com.wisp.core.util.NetUtil.isValidHttpsUrl(it) }
            ?: com.wisp.core.compile.Compiler.DEFAULT_URLTEST_URL

    fun testSingleNode(nodeId: String) = testNodes(listOf(nodeId), batch = false)

    fun batchTestNodes(nodeIds: List<String>) = testNodes(nodeIds, batch = true)

    private fun testNodes(nodeIds: List<String>, batch: Boolean) {
        if (nodeIds.isEmpty()) return
        val sess = processManager.current()
        if (sess == null) {
            if (batch) _state.update { it.copy(errorSequence = it.errorSequence + 1, lastError = "连接代理后可进行测速") }
            return
        }
        scope.launch {
            val probeUrl = currentProbeUrl()
            _state.runNodeTests(nodeIds, batch, isCurrent = { processManager.current() === sess }) { id ->
                sess.apiClient.testProxyDelay(id, url = probeUrl) ?: -1
            }
        }
    }

    fun runConnectivityProbes() {
        val session = processManager.current()
        scope.launch {
            if (processManager.current() !== session) return@launch
            val probes = _state.value.probes
            _state.update { cur -> cur.copy(probes = cur.probes.map { it.copy(testing = true, failed = false) }) }
            val client = buildProbeHttpClient(session)
            val results = coroutineScope {
                probes.map { p ->
                    async(Dispatchers.IO) {
                        val t0 = System.nanoTime()
                        val ok = runCatching {
                            client.newCall(Request.Builder().url(p.url).head().build()).execute().use {
                                it.code in 200..499
                            }
                        }.getOrDefault(false)
                        val ms = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                        if (ok) p.copy(latencyMs = ms, testing = false, failed = false)
                        else p.copy(latencyMs = null, testing = false, failed = true)
                    }
                }.awaitAll()
            }
            _state.update { if (processManager.current() !== session) it else it.copy(probes = results) }
        }
    }

    fun refreshEgressInfo() {
        val session = processManager.current() ?: return
        scope.launch(Dispatchers.IO) {
            if (processManager.current() !== session) return@launch
            val client = buildProbeHttpClient(session)
            val info = runCatching {
                client.newCall(Request.Builder().url("https://ipinfo.io/json").get().build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val txt = resp.body?.let { DesktopHttp.readLimitedText(it, 64 * 1024) } ?: return@runCatching null
                    val obj = Json.parseToJsonElement(txt).jsonObject
                    val ip = obj["ip"]?.jsonPrimitive?.content.orEmpty()
                    val cc = obj["country"]?.jsonPrimitive?.content.orEmpty()
                    val orgRaw = obj["org"]?.jsonPrimitive?.content.orEmpty()
                    val org = orgRaw.replace(Regex("^AS\\d+\\s+"), "").trim()
                    EgressInfo(ip = ip, countryCode = cc, org = org)
                }
            }.getOrNull()
            if (info != null && info.ip.isNotBlank()) {
                _state.update { if (processManager.current() !== session) it else it.copy(egress = info) }
            }
        }
    }

    private fun buildProbeHttpClient(session: RunningCoreSession?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
        if (session != null) {
            val port = session.mixedPort
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)))
        }
        return builder.build()
    }

    private fun startObservers(session: RunningCoreSession, runningProfile: DesktopProfileMeta) {
        trafficJob = scope.launch {
            while (isActive && processManager.current() === session && _state.value.isRunning) {
                val disconnected = CompletableDeferred<Unit>()
                fun publish(sample: TrafficSample?) {
                    _state.update { cur ->
                        if (isActive && processManager.current() === session && cur.isRunning) {
                            cur.withTrafficSample(sample)
                        } else cur
                    }
                }
                val socket = session.apiClient.openTrafficStream(
                    onSample = { publish(it) },
                    onClosed = { disconnected.complete(Unit) },
                )
                try {
                    disconnected.await()
                } finally {
                    socket.cancel()
                }
                // Never present a disconnected stream's last rate as live traffic.
                publish(null)
                delay(1500L)
            }
        }
        pollJob = scope.launch {
            while (isActive && _state.value.isRunning) {
                val epoch = historyEpoch
                val snap = session.apiClient.fetchConnections()
                if (snap != null) opMutex.withLock {
                    if (historyEpoch != epoch || processManager.current() !== session) return@withLock
                    val historyMap = _state.value.recentHistory.asReversed().associateByTo(linkedMapOf()) { it.id }
                    var proxyB = 0L
                    var directB = 0L
                    var blocked = 0
                    for (c in snap.connections) {
                        historyMap[c.id] = c
                    }
                    while (historyMap.size > 200) {
                        val firstKey = historyMap.keys.firstOrNull() ?: break
                        historyMap.remove(firstKey)
                    }
                    val procAcc = linkedMapOf<String, Triple<Long, Int, String>>()
                    val hostAcc = linkedMapOf<String, Pair<Long, Int>>()
                    for (c in historyMap.values) {
                        val bytes = c.downloadBytes + c.uploadBytes
                        when {
                            c.isReject -> blocked++
                            c.isDirect -> directB += bytes
                            else -> proxyB += bytes
                        }
                        val procKey = c.process.ifBlank { "未知进程" }
                        val prevP = procAcc[procKey]
                        procAcc[procKey] = Triple(
                            (prevP?.first ?: 0L) + bytes,
                            (prevP?.second ?: 0) + 1,
                            prevP?.third?.ifBlank { c.processPath } ?: c.processPath,
                        )
                        val hostKey = c.host.ifBlank { c.destinationIp }.ifBlank { "-" }
                        val prevH = hostAcc[hostKey]
                        hostAcc[hostKey] = ((prevH?.first ?: 0L) + bytes) to ((prevH?.second ?: 0) + 1)
                    }
                    val procRank = procAcc.entries
                        .map { (k, v) -> TrafficRankEntry(name = k, bytes = v.first, connections = v.second, processPath = v.third) }
                        .sortedByDescending { it.bytes }
                        .take(50)
                    val hostRank = hostAcc.entries
                        .map { (k, v) -> TrafficRankEntry(name = k, bytes = v.first, connections = v.second) }
                        .sortedByDescending { it.bytes }
                        .take(50)
                    _state.update { cur ->
                        cur.copy(
                            totalDownloadBytes = snap.downloadTotal,
                            totalUploadBytes = snap.uploadTotal,
                            proxyBytes = proxyB,
                            directBytes = directB,
                            blockedCount = blocked,
                            connections = snap.connections.sortedByDescending { it.downloadBytes + it.uploadBytes },
                            recentHistory = historyMap.values.toList().reversed(),
                            processRanking = procRank,
                            hostRanking = hostRank,
                            coreMemoryBytes = snap.memory,
                        )
                    }
                }
                delay(1500L)
            }
        }
        failoverJob = scope.launch {
            var previousFailure: DesktopProfileMeta? = null
            var candidateOffset = 0
            delay(30_000L)
            while (isActive && processManager.current() === session && _state.value.isRunning) {
                if (!settingsStore.current().autoFailover) {
                    previousFailure = null
                    delay(15_000L)
                    continue
                }
                val active = profileStore.current().activeProfile
                val primaryGroup = active?.failoverGroup()
                if (active == null || primaryGroup == null || active.meta.id != runningProfile.id ||
                    active.meta.configVersion != runningProfile.configVersion
                ) {
                    previousFailure = null
                    delay(45_000L)
                    continue
                }
                val nodesById = active.config.nodes.associateBy { it.id }
                val nodeMembers = primaryGroup.members.filter { it in nodesById }.distinct()
                val currentNodeId = primaryGroup.members
                    .firstOrNull { it == active.meta.selections[primaryGroup.id] }
                    ?: primaryGroup.members.firstOrNull()
                if (nodeMembers.size < 2 || currentNodeId == null || currentNodeId !in nodesById) {
                    previousFailure = null
                    delay(45_000L)
                    continue
                }
                val currentDelay = withContext(Dispatchers.IO) { session.apiClient.testProxyDelay(currentNodeId, url = currentProbeUrl()) }
                if (processManager.current() !== session || !_state.value.isRunning) break
                if (currentDelay != null && currentDelay > 0) {
                    previousFailure = null
                    _state.update { cur ->
                        if (processManager.current() !== session) cur
                        else cur.copy(nodeDelays = cur.nodeDelays + (currentNodeId to currentDelay))
                    }
                    delay(45_000L)
                    continue
                }
                _state.update { cur ->
                    if (processManager.current() !== session) cur
                    else cur.copy(nodeDelays = cur.nodeDelays + (currentNodeId to -1))
                }
                if (previousFailure !== active.meta) {
                    previousFailure = active.meta
                    candidateOffset = 0
                    delay(15_000L)
                    continue
                }
                // Keep each sweep bounded without permanently ignoring nodes after the first twelve.
                val alternatives = nodeMembers.filter { it != currentNodeId }
                val candidates = alternatives.drop(candidateOffset).take(12)
                candidateOffset = (candidateOffset + candidates.size) % alternatives.size
                val sem = Semaphore(4)
                val measured = coroutineScope {
                    candidates.map { candidateId ->
                        async(Dispatchers.IO) {
                            sem.withPermit {
                                if (processManager.current() !== session) candidateId to -1
                                else candidateId to (session.apiClient.testProxyDelay(candidateId, url = currentProbeUrl()) ?: -1)
                            }
                        }
                    }.awaitAll().toMap()
                }
                if (processManager.current() !== session || !_state.value.isRunning) break
                _state.update { cur ->
                    if (processManager.current() !== session) cur
                    else cur.copy(nodeDelays = cur.nodeDelays + measured)
                }
                val bestId = pickFailoverCandidate(currentNodeId, nodeMembers, measured)
                if (bestId != null) transition {
                    if (processManager.current() !== session || !_state.value.isRunning ||
                        !settingsStore.current().autoFailover
                    ) return@transition
                    if (!selectNodeLocked(active.meta, primaryGroup.id, bestId, automatic = true)) return@transition
                    val failedName = nodesById[currentNodeId]?.name ?: currentNodeId
                    val bestName = nodesById[bestId]?.name ?: bestId
                    _state.update { cur ->
                        cur.copy(
                            failoverNotice = "节点「$failedName」无响应，已自动切换至「$bestName」",
                            failoverSequence = cur.failoverSequence + 1,
                        )
                    }
                    previousFailure = null
                }
                delay(45_000L)
            }
        }
    }

    private fun stopObservers() {
        trafficJob?.cancel()
        trafficJob = null
        pollJob?.cancel()
        pollJob = null
        failoverJob?.cancel()
        failoverJob = null
    }
}

// Follow the actual selector chain. Never change an unrelated selector when
// the default outbound is a URL test, a direct route or an individual node.
internal fun LoadedDesktopProfile.failoverGroup(): Group? {
    val groups = config.groups.associateBy { it.id }
    val visited = mutableSetOf<String>()
    var group = groups[config.defaultProxy] ?: return null
    while (group.type == GroupType.SELECT && visited.add(group.id)) {
        val selected = meta.selections[group.id]?.takeIf { it in group.members }
            ?: group.members.firstOrNull() ?: return null
        group = groups[selected] ?: return group.takeIf { config.nodes.any { node -> node.id == selected } }
    }
    return null
}

internal fun pickFailoverCandidate(
    currentNodeId: String,
    memberIds: List<String>,
    measuredDelays: Map<String, Int>,
): String? = memberIds
    .asSequence()
    .filter { it != currentNodeId }
    .mapNotNull { id -> measuredDelays[id]?.takeIf { it > 0 }?.let { id to it } }
    .minByOrNull { it.second }
    ?.first

private val dnsExchangedRegex = Regex("""dns:\s+(?:exchanged|cached|lookup)\s+([A-Za-z0-9._-]+?)\.?\s+(?:\d+\s+)?(?:IN\s+)?(A|AAAA|HTTPS|CNAME|TXT|SRV|MX|PTR)\b(.*)$""", RegexOption.IGNORE_CASE)
private val dnsGenericRegex = Regex("""dns:.*?([a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+)\.?\s+->\s+([^\s,]+)""")

internal fun parseDnsLogLine(line: String, id: Long, nowMs: Long): DnsLogEntry? {
    if (!line.contains("dns:", ignoreCase = true)) return null
    val clean = line.replace(Regex("\u001B\\[[;\\d]*m"), "").trim()
    val m1 = dnsExchangedRegex.find(clean)
    if (m1 != null) {
        val domain = m1.groupValues[1].trimEnd('.')
        val recType = m1.groupValues[2].uppercase()
        val tail = m1.groupValues[3].trim()
        val answer = tail.removePrefix("->").trim().take(128)
        return DnsLogEntry(id = id, timeMs = nowMs, domain = domain, recordType = recType, answer = answer)
    }
    val m2 = dnsGenericRegex.find(clean)
    if (m2 != null) {
        return DnsLogEntry(
            id = id,
            timeMs = nowMs,
            domain = m2.groupValues[1].trimEnd('.'),
            recordType = "A",
            answer = m2.groupValues[2],
        )
    }
    return null
}
