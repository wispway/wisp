package com.wisp.app.service

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.wisp.app.corebridge.CoreBridge
import com.wisp.app.corebridge.CoreConnection
import com.wisp.app.corebridge.CoreEventListener
import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.corebridge.CoreGroupItem
import com.wisp.app.corebridge.CoreLogLine
import com.wisp.app.corebridge.CoreStatus
import com.wisp.app.corebridge.PlatformBridge
import com.wisp.app.data.AppSettings
import com.wisp.app.data.AutoUpdatePrefs
import com.wisp.app.data.CompiledRuntime
import com.wisp.app.data.ConnectionStore
import com.wisp.app.data.CurrentProfile
import com.wisp.app.data.LogStore
import com.wisp.app.data.MaintenanceStore
import com.wisp.app.data.NodePref
import com.wisp.app.data.NodePrefsStore
import com.wisp.app.data.NodePickResult
import com.wisp.app.data.nodeParamHash
import com.wisp.app.data.PrepareOutcome
import com.wisp.app.data.PreparedProfile
import com.wisp.app.data.ProfileRepository
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.Redactor
import com.wisp.app.data.ReminderPolicy
import com.wisp.app.data.RuntimeSlot
import com.wisp.app.data.FallbackPicker
import com.wisp.app.data.SettingsResolver
import com.wisp.app.data.SelectionResult
import com.wisp.app.data.SettingsStore
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.data.SpeedTester
import com.wisp.app.data.TrafficSampler
import com.wisp.app.data.UsageStore
import com.wisp.app.data.UsageTracker
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.TrafficSnapshot
import com.wisp.app.data.remapPrefs
import com.wisp.app.data.withNodePrefs
import com.wisp.app.data.NodeProbe
import com.wisp.app.data.GroupStrategy
import com.wisp.app.data.GroupStrategyStore
import com.wisp.app.service.selection.GroupSelectionCoordinator
import com.wisp.app.data.NetworkSceneState
import com.wisp.app.service.network.SessionRouting
import com.wisp.app.service.network.withRouting
import com.wisp.app.service.network.NetworkEnvironment
import com.wisp.app.service.network.NetworkRecoveryCoordinator
import com.wisp.app.service.network.RecoveryPhase
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.ChangeSummary
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.GroupType
import com.wisp.core.model.ImportReport
import com.wisp.core.model.Reserved
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class Origin { UI, TILE, BOOT }

class RunController(
    private val app: Application,
    private val scope: CoroutineScope,
    private val repository: ProfileRepository,
    private val bridge: CoreBridge,
    private val settingsStore: SettingsStore,
    private val logStore: LogStore,
    val connections: ConnectionStore,
    val speedTester: SpeedTester,
    private val notifications: ConnectionNotification,
    private val maintenanceStore: MaintenanceStore,
    private val nodePrefs: NodePrefsStore,
    private val autoUpdateScheduler: AutoUpdateScheduler,
    private val maintenanceNotifications: MaintenanceNotification,
    private val usageStore: UsageStore,
    private val networkEnv: NetworkEnvironment? = null,
    private val nodeProbe: NodeProbe? = null,
    private val networkClock: () -> Long = { System.currentTimeMillis() },
    private val groupStrategyStore: GroupStrategyStore? = null,
    private val temporaryRuleStore: com.wisp.app.data.TemporaryRuleStore? = null,
    private val pauseScheduler: PauseScheduler? = null,
    private val customRuleSetService: com.wisp.app.data.CustomRuleSetService? = null,
    private val appUsageStore: com.wisp.app.data.AppUsageStore? = null,
    private val networkSceneStore: com.wisp.app.data.NetworkSceneStore? = null,
    private val nodeQualityStore: com.wisp.app.data.NodeQualityStore? = null,
) : CoreEventListener {
    private val _state = MutableStateFlow(RunState())
    val state: StateFlow<RunState> = _state.asStateFlow()

    private val _nextLaunchPreview = MutableStateFlow<com.wisp.app.service.network.NextLaunchPreview?>(null)
    val nextLaunchPreview: StateFlow<com.wisp.app.service.network.NextLaunchPreview?> = _nextLaunchPreview.asStateFlow()
    private var previewJob: Job? = null

    private val _permissionRequests = MutableSharedFlow<Intent>(extraBufferCapacity = 2)
    val permissionRequests: SharedFlow<Intent> = _permissionRequests

    private val trafficSampler = TrafficSampler()
    private val _traffic = MutableStateFlow(TrafficSnapshot())
    val traffic: StateFlow<TrafficSnapshot> = _traffic.asStateFlow()
    private val usageTracker = UsageTracker()
    private val appUsageTracker = com.wisp.app.data.AppUsageTracker()
    private var usageTicks = 0
    @Volatile private var latestStatus: CoreStatus? = null
    @Volatile private var latestStatusAtMs: Long? = null
    @Volatile private var uiForeground = false
    @Volatile private var screenInteractive = true
    @Volatile private var screenOffSinceMs: Long? = null
    @Volatile private var deviceIdleSinceMs: Long? = null
    private var widgetRateTicks = 0
    private var widgetSelections = emptyMap<String, String>()
    private var inspectors = 0
    private var sceneEvalJob: Job? = null

    private fun syncAppUsageCollection() {
        val enabled = active != null && screenInteractive && deviceIdleSinceMs == null && !uiForeground && inspectors <= 0
        bridge.setCollectAppUsage(enabled)
    }

    fun setUiForeground(foreground: Boolean) {
        uiForeground = foreground
        bridge.setObserveConnections(foreground || inspectors > 0)
        syncAppUsageCollection()
        if (foreground && _state.value.phase == ConnPhase.CONNECTED) {
            connections.expireRecent()
            _traffic.value = trafficSampler.snapshot()
        }
    }

    /** A sheet can stay open while the user switches to the app being inspected. Main thread only. */
    suspend fun observeForInspection(window: Long, ingest: (List<ConnectionUi>, List<ConnectionUi>) -> Unit) {
        inspectors++
        try {
            bridge.setObserveConnections(true)
            syncAppUsageCollection()
            combine(connections.allActive, connections.recentClosed, connections.window) { active, closed, id ->
                Triple(active, closed, id)
            }.takeWhile { it.third == window && connections.window.value == window }
                .collect { (active, closed) -> ingest(active, closed) }
        } finally {
            inspectors--
            bridge.setObserveConnections(uiForeground || inspectors > 0)
            syncAppUsageCollection()
        }
    }

    /** Coordinates group probing throttle and gentle wake verification across screen-off / Doze cycles. */
    fun onDevicePowerStateChanged(screenInteractive: Boolean, deviceIdle: Boolean) {
        this.screenInteractive = screenInteractive
        val now = networkClock()
        val prevIdleStart = deviceIdleSinceMs
        val prevScreenOffStart = screenOffSinceMs
        if (deviceIdle) {
            if (deviceIdleSinceMs == null) deviceIdleSinceMs = now
        } else {
            deviceIdleSinceMs = null
        }
        if (!screenInteractive) {
            if (screenOffSinceMs == null) screenOffSinceMs = now
        } else {
            screenOffSinceMs = null
        }
        syncAppUsageCollection()
        groupSelectionCoordinator?.setPowerState(interactive = screenInteractive, idle = deviceIdle)
        val wokeFromDoze = prevIdleStart != null && !deviceIdle
        val wokeScreen = prevScreenOffStart != null && screenInteractive
        if (wokeFromDoze || wokeScreen) {
            val sleepStart = listOfNotNull(prevIdleStart, prevScreenOffStart).minOrNull()
            val sleptMs = if (sleepStart != null) (now - sleepStart).coerceAtLeast(0L) else 0L
            recoveryCoordinator?.onDeviceWake(sleptMs)
        }
    }

    private val gate = Mutex()
    private val picks = PickExecutor(scope)
    private var transitionJob: Job? = null
    private var cleanupJob: Job? = null
    private var pauseJob: Job? = null
    @Volatile private var active: ActiveSession? = null
    private var pendingConnect: PendingConnect? = null
    @Volatile private var sessionEpoch = 0L
    private var serviceAwait: ServiceAwait? = null

    @Volatile
    private var liveService: WispVpnService? = null

    data class ActiveProxy(val nodeId: String, val name: String)

    private data class PendingConnect(val origin: Origin)
    private data class ServiceAwait(val epoch: Long, val deferred: CompletableDeferred<WispVpnService>)
    private class StaleSessionException : CancellationException("会话已过期")

    private data class ActiveSession(
        val epoch: Long,
        val routing: SessionRouting,
        val profile: CurrentProfile,
        // Keep the unmodified base for leaving a scene; publish only the settings used by the kernel.
        val effective: EffectiveSettings,
        val compiled: CompiledRuntime,
        val warnings: List<Diagnostic>,
        @Volatile var service: WispVpnService? = null,
        var timeoutJob: Job? = null,
    ) {
        val mode get() = routing.mode
        val selections get() = routing.selections
    }

    // Prevent another import/delete from collecting files belonging to a prepared candidate.
    private val profileWrites = Mutex()

    val recoveryCoordinator: NetworkRecoveryCoordinator? = networkEnv?.let { env ->
        NetworkRecoveryCoordinator(
            scope = scope,
            env = env,
            settingsProvider = { settingsStore.current() },
            host = RecoveryHost(),
            clock = networkClock,
        )
    }

    init {
        bridge.listener = this
    }

    private inner class RecoveryHost : NetworkRecoveryCoordinator.Host {
        override fun activeSession(): NetworkRecoveryCoordinator.ActiveRecoverySession? {
            val s = _state.value
            val session = active ?: return null
            if (s.phase != ConnPhase.CONNECTED || session.mode == ProxyMode.DIRECT || sessionEpoch != session.epoch) return null
            val nodeId = DefaultProxyResolver.resolveNodeDown(
                session.profile.config, s.groups, session.selections, session.profile.config.defaultProxy,
            )
            // A running profile's summary is a launch snapshot. Scheme edits update the index.
            val saved = repository.index.value.profiles.firstOrNull { it.id == session.profile.summary.id } ?: return null
            val persisted = Scheme.normalize(saved.scheme)
            val applied = Scheme.normalize(s.appliedPolicy?.scheme ?: session.compiled.appliedPolicy?.scheme ?: persisted)
            return NetworkRecoveryCoordinator.ActiveRecoverySession(
                epoch = session.epoch,
                profileId = session.profile.summary.id,
                mode = session.mode,
                persistedScheme = persisted,
                appliedScheme = applied,
                activeNodeId = nodeId,
                scenesManaged = networkSceneStore != null,
            )
        }

        override fun onNetworkIdentityChanged() {
            scheduleNextLaunchPreview()
            if (_state.value.phase == ConnPhase.CONNECTED) scheduleSceneEvaluation("网络变化")
        }

        override suspend fun probeProxy(nodeId: String, timeoutMs: Long): Boolean {
            val probe = nodeProbe ?: return true
            val session = active
            val delayMs = try {
                probe.testNode(nodeId, NodeProbe.SPEED_TARGETS, timeoutMs)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (session != null && active === session && nodeQualityStore != null) {
                val profileId = session.profile.summary.id
                scope.launch { nodeQualityStore.record(profileId, nodeId, ok = delayMs != null, latencyMs = delayMs) }
            }
            return delayMs != null
        }

        override suspend fun softReload(epoch: Long, targetScheme: String, reason: String): Boolean =
            performSoftReload(epoch, targetScheme, reason)

        override fun recordEvent(message: String, isWarning: Boolean) {
            logStore.add(if (isWarning) LogStore.LEVEL_WARN else LogStore.LEVEL_INFO, message)
        }

        override fun setTrafficProofWatch(nodeId: String?, sinceMs: Long) {
            bridge.setTrafficProofTarget(nodeId, sinceMs)
        }

        override fun onNetworkAvailabilityChanged(available: Boolean) {
            groupSelectionCoordinator?.setNetworkAvailable(available)
        }

        override fun onActiveNodeProbingFailed(epoch: Long, nodeId: String) {
            if (sessionEpoch != epoch || _state.value.phase != ConnPhase.CONNECTED) return
            groupSelectionCoordinator?.triggerImmediateCheck()
        }
    }

    val groupSelectionCoordinator: GroupSelectionCoordinator? = groupStrategyStore?.let { store ->
        nodeProbe?.let { probe ->
            GroupSelectionCoordinator(
                scope = scope,
                strategyProvider = { store.current() },
                probe = probe,
                host = GroupSelectionHost(),
            )
        }
    }

    private inner class GroupSelectionHost : GroupSelectionCoordinator.Host {
        override fun activeSession(): GroupSelectionCoordinator.GroupSession? {
            val s = _state.value
            val session = active ?: return null
            if (s.phase != ConnPhase.CONNECTED || session.mode == ProxyMode.DIRECT ||
                sessionEpoch != session.epoch
            ) return null
            return GroupSelectionCoordinator.GroupSession(
                epoch = session.epoch,
                profileId = session.profile.summary.id,
                mode = session.mode,
                config = session.compiled.appliedConfig,
                kernelGroups = s.groups,
                selections = session.selections,
            )
        }

        override suspend fun applyRuntimeSelection(epoch: Long, groupId: String, nodeId: String): Boolean = gate.withLock {
            val session = active ?: return@withLock false
            if (sessionEpoch != epoch || session.epoch != epoch || _state.value.phase != ConnPhase.CONNECTED || session.mode == ProxyMode.DIRECT) {
                return@withLock false
            }
            if (session.routing.pins(groupId)) return@withLock false
            val key = GroupStrategy.keyFor(session.profile.config.id, groupId)
            if (groupStrategyStore?.current()?.get(key)?.isAutoManaged != true || !isEpochCurrent(epoch)) return@withLock false
            val group = session.profile.config.groups.firstOrNull { it.id == groupId } ?: return@withLock false
            if (group.type != GroupType.SELECT || nodeId !in group.members ||
                session.profile.config.nodes.none { it.id == nodeId }
            ) return@withLock false
            try {
                bridge.selectOutbound(groupId, nodeId)
            } catch (t: Throwable) {
                logStore.add(LogStore.LEVEL_WARN, "自动切换出站失败：${Redactor.sanitize(t.message ?: "未知错误")}")
                return@withLock false
            }
            val confirmed = withTimeoutOrNull(3_000L) {
                _state.first { st -> st.groups.any { it.tag == groupId && it.selected == nodeId } }
            } != null
            if (!confirmed || sessionEpoch != epoch || active?.epoch != session.epoch) return@withLock false
            // Runtime-only selection: updated in memory so soft reloads keep it, never written to savedSelections.
            active = session.copy(routing = session.routing.select(groupId, nodeId, manual = false))
            val groupName = group.name
            val nodeName = resolveMemberName(session.profile.config, nodeId)
            logStore.add(LogStore.LEVEL_INFO, "分组自动选择：$groupName → $nodeName（运行时不改持久手选）")
            true
        }

        override fun recordEvent(message: String, isWarning: Boolean) {
            logStore.add(if (isWarning) LogStore.LEVEL_WARN else LogStore.LEVEL_INFO, message)
        }
    }

    /** Internal recovery reload through applyReload; never persists scheme and keeps session uptime. */
    internal suspend fun performSoftReload(epoch: Long, targetScheme: String, reason: String): Boolean = gate.withLock {
        val session = active ?: return@withLock false
        if (sessionEpoch != epoch || _state.value.phase != ConnPhase.CONNECTED || session.mode == ProxyMode.DIRECT) {
            return@withLock false
        }
        val compiled = try {
            session.routing.compile(
                repository, session.profile.config, session.profile.manifest, session.effective,
                session.compiled.slot.alternate(),
                appliedScheme = if (networkSceneStore != null) session.routing.scheme else targetScheme,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            logStore.add(LogStore.LEVEL_WARN, "$reason：编译失败 ${Redactor.sanitize(t.message ?: "")}")
            return@withLock false
        }
        when (val ro = applyReload(session, compiled) { /* runtime-only scheme: no repository.setScheme */ }) {
            is ReloadOutcome.Success -> {
                if (!isEpochCurrent(session.epoch)) return@withLock false
                active = session.copy(compiled = compiled, warnings = compiled.warnings)
                _state.update {
                    it.copy(
                        appliedPolicy = compiled.appliedPolicy,
                        appliedEffective = session.routing.effectiveSettingsFor(session.effective),
                        runtimeWarnings = compiled.warnings,
                        policyDirty = false,
                        nodeDirty = false,
                    )
                }
                true
            }
            is ReloadOutcome.FailedRestored -> {
                logStore.add(LogStore.LEVEL_WARN, "$reason：内部重载失败，已保持原连接")
                false
            }
            is ReloadOutcome.FailedUnrecoverable -> {
                fullStopUnrecoverable(ro.newReason, ro.restoreReason)
                false
            }
        }
    }

    val temporaryCoordinator: com.wisp.app.service.temporary.TemporaryRuleCoordinator? =
        temporaryRuleStore?.let { store ->
            repositoryPolicyStore()?.let { policyStore ->
                com.wisp.app.service.temporary.TemporaryRuleCoordinator(
                    store = store,
                    policyStore = policyStore,
                    host = TemporaryHost(),
                    clock = networkClock,
                )
            }
        }

    private fun repositoryPolicyStore(): com.wisp.app.data.PolicyStore? =
        repository.exposePolicyStore()

    private inner class TemporaryHost : com.wisp.app.service.temporary.TemporaryRuleCoordinator.Host {
        override fun activeContext(): com.wisp.app.service.temporary.TemporaryRuleCoordinator.ActiveContext? {
            val s = _state.value
            val session = active ?: return null
            if (s.phase != ConnPhase.CONNECTED || sessionEpoch != session.epoch) return null
            val token = temporaryRuleStore?.currentSessionToken().orEmpty()
            return com.wisp.app.service.temporary.TemporaryRuleCoordinator.ActiveContext(
                epoch = session.epoch,
                sessionId = token,
                profileId = session.profile.summary.id,
                isRuleMode = session.mode == ProxyMode.RULE && (s.activeMode ?: session.mode) == ProxyMode.RULE,
            )
        }

        override suspend fun applyCandidate(
            epoch: Long,
            profileId: String,
            candidateTemp: List<com.wisp.core.policy.TemporaryException>,
            candidatePolicy: com.wisp.core.policy.ProfilePolicy,
            commit: suspend () -> Unit,
        ): Boolean = gate.withLock {
            val session = active ?: return@withLock false
            if (sessionEpoch != epoch || session.epoch != epoch || _state.value.phase != ConnPhase.CONNECTED ||
                session.mode != ProxyMode.RULE || session.profile.summary.id != profileId || transitionJob?.isActive == true
            ) return@withLock false
            // Preserve the runtime applied scheme (including per-network auto override) and uptime.
            val appliedScheme = session.compiled.appliedPolicy?.scheme ?: _state.value.appliedPolicy?.scheme
            val compiled = try {
                session.routing.compile(
                    repository, session.profile.config, session.profile.manifest, session.effective,
                    session.compiled.slot.alternate(), appliedScheme = appliedScheme,
                    policy = candidatePolicy, temporaryRules = candidateTemp,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logStore.add(LogStore.LEVEL_WARN, "临时规则编译失败：${Redactor.sanitize(t.message ?: "")}")
                return@withLock false
            }
            when (val ro = applyReload(session, compiled, preserveSessionMemory = true) {
                commit()
                check(isEpochCurrent(epoch)) { "连接已结束" }
            }) {
                is ReloadOutcome.Success -> {
                    if (!isEpochCurrent(epoch)) return@withLock false
                    active = session.copy(compiled = compiled, warnings = compiled.warnings)
                    _state.update {
                        it.copy(
                            appliedPolicy = compiled.appliedPolicy,
                            runtimeWarnings = compiled.warnings,
                            policyDirty = false, nodeDirty = false,
                            appPolicyAppliedGen = emptyMap(), rulesAppliedGen = connections.generation,
                            error = null,
                        )
                    }
                    true
                }
                is ReloadOutcome.FailedRestored -> {
                    _state.update { it.copy(banner = "临时规则应用失败，已恢复原规则") }
                    logStore.add(LogStore.LEVEL_WARN, "临时规则应用失败，已恢复原配置：${Redactor.sanitize(ro.reason)}")
                    false
                }
                is ReloadOutcome.FailedUnrecoverable -> {
                    fullStopUnrecoverable(ro.newReason, ro.restoreReason)
                    false
                }
            }
        }

        override fun log(message: String, isWarning: Boolean) {
            logStore.add(if (isWarning) LogStore.LEVEL_WARN else LogStore.LEVEL_INFO, message)
        }
    }

    val appPolicyCoordinator: com.wisp.app.service.policy.AppPolicyCoordinator =
        com.wisp.app.service.policy.AppPolicyCoordinator(
            policyStore = repository.exposePolicyStore(),
            host = AppPolicyHost(),
            owner = scope,
            mutex = gate,
        )

    private inner class AppPolicyHost : com.wisp.app.service.policy.AppPolicyCoordinator.Host {
        override fun canAssign(packageName: String): Boolean = packageName != app.packageName && isInstalled(packageName)

        override fun isCurrent(profileId: String): Boolean = repository.index.value.currentId == profileId &&
            (_state.value.runningProfileId ?: profileId) == profileId

        override fun activeContext(): com.wisp.app.service.policy.AppPolicyCoordinator.ActiveContext? {
            val s = _state.value
            val session = active ?: return null
            if (s.phase != ConnPhase.CONNECTED || sessionEpoch != session.epoch) return null
            return com.wisp.app.service.policy.AppPolicyCoordinator.ActiveContext(
                epoch = session.epoch,
                profileId = session.profile.summary.id,
                isRuleMode = session.mode == ProxyMode.RULE && (s.activeMode ?: session.mode) == ProxyMode.RULE,
            )
        }

        override suspend fun loadConfig(profileId: String): com.wisp.core.model.WispConfig? =
            repository.loadProfile(profileId)?.config

        override suspend fun applyCandidate(
            epoch: Long,
            profileId: String,
            affectedPackages: Set<String>,
            candidatePolicy: com.wisp.core.policy.ProfilePolicy,
            commit: suspend () -> Unit,
        ): Int? { // Coordinator holds the session gate through validation, activation and commit.
            val session = active ?: return null
            if (sessionEpoch != epoch || session.epoch != epoch || _state.value.phase != ConnPhase.CONNECTED ||
                session.mode != ProxyMode.RULE || session.profile.summary.id != profileId || transitionJob?.isActive == true
            ) return null
            val appliedScheme = session.compiled.appliedPolicy?.scheme ?: _state.value.appliedPolicy?.scheme
            val activeTemp = temporaryRuleStore?.activeFor(profileId).orEmpty()
            val compiled = try {
                session.routing.compile(
                    repository, session.profile.config, session.profile.manifest, session.effective,
                    session.compiled.slot.alternate(), appliedScheme = appliedScheme,
                    policy = candidatePolicy, temporaryRules = activeTemp,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logStore.add(LogStore.LEVEL_WARN, "应用分流编译失败：${Redactor.sanitize(t.message ?: "")}")
                return null
            }
            return when (val ro = applyReload(session, compiled, preserveSessionMemory = true) {
                commit()
                check(isEpochCurrent(epoch)) { "连接已结束" }
            }) {
                is ReloadOutcome.Success -> {
                    if (!isEpochCurrent(epoch)) return null
                    val gen = connections.generation
                    active = session.copy(compiled = compiled, warnings = compiled.warnings)
                    _state.update {
                        it.copy(
                            appliedPolicy = compiled.appliedPolicy,
                            runtimeWarnings = compiled.warnings,
                            policyDirty = false,
                            nodeDirty = false,
                            error = null,
                            appPolicyAppliedGen = it.appPolicyAppliedGen + affectedPackages.associateWith { gen },
                        )
                    }
                    gen
                }
                is ReloadOutcome.FailedRestored -> {
                    _state.update { it.copy(banner = "应用分流未能生效，已保留原策略") }
                    logStore.add(LogStore.LEVEL_WARN, "应用分流应用失败，已恢复原配置：${Redactor.sanitize(ro.reason)}")
                    null
                }
                is ReloadOutcome.FailedUnrecoverable -> {
                    fullStopUnrecoverable(ro.newReason, ro.restoreReason)
                    null
                }
            }
        }

        override fun log(message: String, isWarning: Boolean) {
            logStore.add(if (isWarning) LogStore.LEVEL_WARN else LogStore.LEVEL_INFO, message)
        }
    }

    /** An explicit, global scope change, separate from the profile's routing policy. */
    internal suspend fun excludeAppFromVpn(profileId: String, packageName: String): String? = scope.async {
        try {
            gate.withLock {
                val session = active
                if (session == null || !isEpochCurrent(session.epoch) || _state.value.phase != ConnPhase.CONNECTED ||
                    session.profile.summary.id != profileId || transitionJob?.isActive == true ||
                    repository.exposePolicyStore().current().effectiveAppPolicy(profileId, packageName).first != Targets.DIRECT
                ) return@withLock "状态已变更，请重新确认"
                val current = settingsStore.current()
                val next = SettingsResolver.excludingApp(current, packageName) { it != app.packageName && isInstalled(it) }
                    ?: return@withLock "应用不可用或已是仅代理列表中的最后一个应用"
                if (!reloadSettingsLocked(session, settings = next) { settingsStore.commitPerApp(current, next) }) {
                    return@withLock "排除未生效，请检查代理范围"
                }
                logStore.add(LogStore.LEVEL_INFO, "已从代理范围排除：$packageName")
                null
            }
        } catch (_: Exception) {
            "未能修改代理范围，请重试"
        }
    }.await()

    val policyCoordinator: com.wisp.app.service.policy.PolicyTransactionCoordinator =
        com.wisp.app.service.policy.PolicyTransactionCoordinator(
            policyStore = repository.exposePolicyStore(),
            host = PolicyTransactionHost(),
            ruleCache = customRuleSetService,
            owner = scope,
            mutex = gate,
        )

    private inner class PolicyTransactionHost : com.wisp.app.service.policy.PolicyTransactionCoordinator.Host {
        override fun canAssignApp(packageName: String): Boolean = packageName != app.packageName && isInstalled(packageName)

        override fun isCurrent(profileId: String): Boolean = repository.index.value.currentId == profileId &&
            (_state.value.runningProfileId ?: profileId) == profileId

        override fun activeContext(): com.wisp.app.service.policy.PolicyTransactionCoordinator.ActiveContext? {
            val s = _state.value
            val session = active ?: return null
            if (s.phase != ConnPhase.CONNECTED || sessionEpoch != session.epoch) return null
            return com.wisp.app.service.policy.PolicyTransactionCoordinator.ActiveContext(
                epoch = session.epoch,
                profileId = session.profile.summary.id,
                isRuleMode = session.mode == ProxyMode.RULE && (s.activeMode ?: session.mode) == ProxyMode.RULE,
            )
        }

        override suspend fun loadConfig(profileId: String): com.wisp.core.model.WispConfig? =
            repository.loadProfile(profileId)?.config

        override suspend fun applyCandidate(
            epoch: Long,
            profileId: String,
            affectedPackages: Set<String>,
            candidateState: com.wisp.app.data.PolicyState,
            commit: suspend () -> Unit,
        ): Int? {
            val session = active ?: return null
            if (sessionEpoch != epoch || session.epoch != epoch || _state.value.phase != ConnPhase.CONNECTED ||
                session.mode != ProxyMode.RULE || session.profile.summary.id != profileId || transitionJob?.isActive == true
            ) return null
            val appliedScheme = session.compiled.appliedPolicy?.scheme ?: _state.value.appliedPolicy?.scheme
            val activeTemp = temporaryRuleStore?.activeFor(profileId).orEmpty()
            val previous = repository.exposePolicyStore().current()
            val affectsAll = previous.adSettings != candidateState.adSettings ||
                previous.customRuleSets != candidateState.customRuleSets ||
                previous.global.personalRules != candidateState.global.personalRules ||
                previous.policyFor(profileId).personalRules != candidateState.policyFor(profileId).personalRules
            val compiled = try {
                session.routing.compile(
                    repository, session.profile.config, session.profile.manifest, session.effective,
                    session.compiled.slot.alternate(), appliedScheme = appliedScheme,
                    policy = candidateState.policyFor(profileId),
                    adSettings = candidateState.adSettings,
                    temporaryRules = activeTemp,
                    globalPolicy = candidateState.global,
                    customRuleSets = candidateState.customRuleSets,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logStore.add(LogStore.LEVEL_WARN, "策略编译失败：${Redactor.sanitize(t.message ?: "")}")
                return null
            }
            return when (val ro = applyReload(session, compiled, preserveSessionMemory = true) {
                commit()
                check(isEpochCurrent(epoch)) { "连接已结束" }
            }) {
                is ReloadOutcome.Success -> {
                    if (!isEpochCurrent(epoch)) return null
                    val gen = connections.generation
                    active = session.copy(compiled = compiled, warnings = compiled.warnings)
                    _state.update {
                        it.copy(
                            appliedPolicy = compiled.appliedPolicy,
                            runtimeWarnings = compiled.warnings,
                            policyDirty = false,
                            nodeDirty = false,
                            error = null,
                            rulesAppliedGen = if (affectsAll) gen else it.rulesAppliedGen,
                            appPolicyAppliedGen = if (affectsAll) emptyMap()
                                else it.appPolicyAppliedGen + affectedPackages.associateWith { gen },
                        )
                    }
                    gen
                }
                is ReloadOutcome.FailedRestored -> {
                    _state.update { it.copy(banner = "策略未能生效，已保留原设置") }
                    logStore.add(LogStore.LEVEL_WARN, "策略应用失败，已恢复原配置：${Redactor.sanitize(ro.reason)}")
                    null
                }
                is ReloadOutcome.FailedUnrecoverable -> {
                    fullStopUnrecoverable(ro.newReason, ro.restoreReason)
                    null
                }
            }
        }

        override fun log(message: String, isWarning: Boolean) {
            logStore.add(if (isWarning) LogStore.LEVEL_WARN else LogStore.LEVEL_INFO, message)
        }
    }

    private fun endTemporarySession() {
        val store = temporaryRuleStore ?: return
        val ended = store.invalidateSessionNow()
        if (ended.isNotEmpty()) scope.launch { store.endSessionCleanup(ended) }
    }

    fun recoverNow() {
        recoveryCoordinator?.recoverNow()
    }

    fun start() {
        pauseScheduler?.pendingDeadline()?.let { until ->
            _state.update { it.copy(pausedUntilMs = until) }
        }
        temporaryCoordinator?.start(scope)
        groupSelectionCoordinator?.let { gc ->
            gc.start()
            scope.launch {
                _state.map { s -> Triple(s.phase, s.runningProfileId, active?.epoch) }.distinctUntilChanged().collect { (phase, _, _) ->
                    if (phase == ConnPhase.CONNECTED) {
                        gc.notifySessionChanged()
                    } else {
                        gc.onSessionCancelled()
                        // Wait for recovery to identify a usable link before the first automatic round.
                        if (recoveryCoordinator != null) gc.setNetworkAvailable(false)
                    }
                }
            }
        }
        recoveryCoordinator?.let { rc ->
            rc.start()
            scope.launch {
                _state.map { s -> Triple(s.phase, s.runningProfileId, active?.epoch) }.distinctUntilChanged().collect { (phase, _, epoch) ->
                    if (phase == ConnPhase.CONNECTED && epoch != null) rc.onSessionEpochStarted(epoch)
                    else rc.onSessionCancelled()
                }
            }
            scope.launch {
                _state.map { it.groups }.distinctUntilChanged().collect { groups ->
                    // During a kernel reload the empty group list is a transient reset, not a switch.
                    if (groups.isNotEmpty()) rc.onGroupsChanged()
                }
            }
            scope.launch {
                rc.state.collect { r ->
                    _state.update { st -> if (st.recovery == r) st else st.copy(recovery = r) }
                }
            }
        }
        networkSceneStore?.let { store ->
            scope.launch {
                var first = true
                store.state.collect {
                    scheduleNextLaunchPreview()
                    if (first) {
                        first = false
                    } else {
                        scheduleSceneEvaluation("场景配置更新")
                    }
                }
            }
        }
        scope.launch {
            repository.index.collect { scheduleNextLaunchPreview() }
        }
        scope.launch {
            nodePrefs.state.collect { scheduleNextLaunchPreview() }
        }
        scope.launch {
            _state.map { it.phase to it.pausedUntilMs }.distinctUntilChanged().collect {
                com.wisp.app.shortcut.WispShortcuts.sync(app, _state.value)
                syncAppUsageCollection()
                if (_state.value.phase == ConnPhase.CONNECTED) {
                    scheduleSceneEvaluation("会话已建立")
                } else if (_state.value.phase == ConnPhase.DISCONNECTED) {
                    sceneEvalJob?.cancel()
                    scheduleNextLaunchPreview()
                }
            }
        }
        scope.launch {
            combine(settingsStore.flow, repository.currentConfig) { settings, config -> settings to config }
                .collect { (settings, config) ->
                    val mode = modeOf(settings.mode)
                    widgetSelections = settings.savedSelections[config?.id].orEmpty()
                    val desired = config?.let {
                        SettingsResolver.effectiveSettings(it, settings, ::isInstalled, app.packageName)
                    }
                    _state.update { it.copy(mode = mode, desiredEffective = desired) }
                    scheduleNextLaunchPreview()
                    if (_state.value.phase == ConnPhase.DISCONNECTED) refreshWidgetsNow()
                }
        }
        scope.launch {
            _state.map { s ->
                if (s.phase != ConnPhase.CONNECTING && s.phase != ConnPhase.CONNECTED) null
                else NotificationContent(
                    s.phase,
                    s.activeMode ?: s.mode,
                    s.runningProfileName,
                    resolveActualNode(s),
                    s.connectionHealth(),
                )
            }.distinctUntilChanged().collect { content ->
                if (content != null) updateNotification(content)
            }
        }
        scope.launch {
            _state.map { s ->
                listOf(
                    s.phase,
                    s.activeMode ?: s.mode,
                    s.runningProfileName,
                    resolveActualNode(s),
                    s.connectionHealth(),
                    s.pausedUntilMs,
                )
            }.distinctUntilChanged().collect {
                refreshWidgetsNow()
            }
        }
        // One sample per second for the current session only; cleared on connect/disconnect/reload.
        scope.launch {
            while (true) {
                delay(1_000L)
                val s = _state.value
                if (s.phase == ConnPhase.CONNECTED) {
                    val now = System.currentTimeMillis()
                    val st = latestStatus
                    val stAt = latestStatusAtMs
                    val snap = trafficSampler.tick(now, st, stAt)
                    if (uiForeground) {
                        _traffic.value = snap
                        connections.expireRecent(now)
                    }
                    recordUsage(st, stAt ?: now)
                    usageTicks++
                    if (usageTicks >= USAGE_FLUSH_TICKS) {
                        usageTicks = 0
                        if (usageStore.isDirty()) runCatching { usageStore.flush() }
                        if (appUsageStore?.isDirty() == true) runCatching { appUsageStore.flush() }
                    }
                    widgetRateTicks++
                    if (widgetRateTicks >= 3) {
                        widgetRateTicks = 0
                        if (screenInteractive) refreshWidgetsNow(snap.latestDown, snap.latestUp, ratesOnly = true)
                    }
                } else {
                    widgetRateTicks = 0
                }
            }
        }
    }

    fun refreshWidgetsNow(
        downRate: Long? = _traffic.value.latestDown,
        upRate: Long? = _traffic.value.latestUp,
        ratesOnly: Boolean = false,
    ) {
        runCatching {
            com.wisp.app.widget.WispWidgetUpdater.refresh(app, ratesOnly) {
                val s = _state.value
                val cfg = repository.currentConfig.value
                val offline = s.phase == ConnPhase.DISCONNECTED
                val nodeName = resolveActualNode(s) ?: cfg?.let {
                    DefaultProxyResolver.view(it, s.groups, widgetSelections).label
                }
                com.wisp.app.widget.WidgetPresentation.build(
                    state = s,
                    profileName = s.runningProfileName ?: cfg?.name,
                    activeNodeName = nodeName,
                    downBytesPerSec = downRate,
                    upBytesPerSec = upRate,
                    today = if (offline) usageStore.snapshot().day else com.wisp.app.data.UsageAmount(),
                    consentRequired = offline && runCatching { VpnService.prepare(app) != null }.getOrDefault(true),
                )
            }
        }
    }

    /** Adds one verified kernel session delta to the local usage totals; never guesses from rates. */
    private fun recordUsage(status: CoreStatus?, atMs: Long) {
        val st = status ?: return
        val at = if (atMs > 0L) atMs else System.currentTimeMillis()
        val conns = connections.total.value.coerceAtLeast(st.connectionsIn)
        usageTracker.observeConnections(conns)
        usageTracker.observe(st.trafficAvailable, st.uplinkTotal, st.downlinkTotal, at) { du, dd, whenMs ->
            usageStore.record(du, dd, whenMs)
        }
    }

    private fun settleUsage() {
        val now = System.currentTimeMillis()
        recordUsage(latestStatus, latestStatusAtMs ?: now)
        val started = _state.value.startedAtMs
        val name = active?.profile?.config?.name ?: _state.value.runningProfileName.orEmpty()
        if (started != null && started > 0L && now > started) {
            usageStore.recordLastSession(
                com.wisp.app.data.LastSessionSummary(
                    profileName = name,
                    startedAtMs = started,
                    endedAtMs = now,
                    durationMs = (now - started).coerceAtLeast(1_000L),
                    upBytes = usageTracker.sessionUp,
                    downBytes = usageTracker.sessionDown,
                    peakConnections = usageTracker.peakConnections,
                ),
            )
        }
    }

    private fun clearTraffic(reloading: Boolean = false) {
        latestStatus = null
        latestStatusAtMs = null
        trafficSampler.reset()
        _traffic.value = TrafficSnapshot()
        if (reloading) {
            usageTracker.rebase()
        } else {
            usageTracker.endSession()
            appUsageTracker.resetSession()
        }
        usageTicks = 0
        if (usageStore.isDirty()) scope.launch { runCatching { usageStore.flush() } }
        if (appUsageStore?.isDirty() == true) scope.launch { runCatching { appUsageStore.flush() } }
    }

    fun dismissMissingNodeNotice() {
        _state.update { it.copy(missingNodeNotice = null) }
    }

    fun dismissSceneNotice() {
        _state.update { it.copy(activeSceneNotice = null) }
    }

    fun restoreActiveScene() {
        scope.launch { evaluateNetworkSceneLocked("恢复网络场景", restore = true) }
    }

    private fun scheduleNextLaunchPreview() {
        previewJob?.cancel()
        previewJob = scope.launch {
            val currentId = repository.index.value.currentId
            val preview = try {
                currentId?.let { computePreviewFor(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logStore.add(LogStore.LEVEL_WARN, "下次连接预览暂不可用")
                null
            }
            if (!isActive || currentId != repository.index.value.currentId) return@launch
            _nextLaunchPreview.value = preview
            if (preview != null && _state.value.phase == ConnPhase.DISCONNECTED) {
                _state.update { st ->
                    if (st.desiredEffective == preview.effectiveSettings) st
                    else st.copy(desiredEffective = preview.effectiveSettings)
                }
            }
        }
    }

    /** Exact single-source-of-truth prediction for what connecting [profileId] will run right now. */
    suspend fun computePreviewFor(profileId: String): com.wisp.app.service.network.NextLaunchPreview? =
        withContext(Dispatchers.IO) {
            val loaded = repository.loadProfile(profileId, applyPrefs = false) ?: return@withContext null
            val settings = settingsStore.current()
            val scenes = networkSceneStore?.current() ?: NetworkSceneState()
            val network = if (scenes.enabled) runCatching { networkEnv?.current() }.getOrNull() else null
            val pending = if (loaded.summary.pendingUpdate != null) {
                repository.loadPending(profileId)?.config
            } else null
            SessionRouting.resolveNextLaunch(
                profileId = profileId,
                profileName = loaded.summary.name,
                currentConfig = loaded.config,
                savedScheme = loaded.summary.scheme,
                settings = settings,
                scenes = scenes,
                network = network,
                pendingConfig = pending,
                packageFilter = ::isInstalled,
                selfPackage = app.packageName,
                preferredFallback = fallbackPickerFor(profileId),
                nodePrefs = nodePrefs.prefsFor(profileId),
            )
        }

    private fun fallbackPickerFor(profileId: String): FallbackPicker =
        { lostNode, candidates, config, remap ->
            nodeQualityStore?.pickBestFallback(profileId, lostNode, candidates, config, remappedNodeIds = remap)
                ?: pickRegionFallback(lostNode, candidates, config)
        }

    private fun pickRegionFallback(lostNode: com.wisp.core.model.Node?, candidates: List<String>, config: WispConfig): String? {
        val lostRegion = lostNode?.name?.let(com.wisp.app.data.NodeRegionClassifier::classify)
            ?.takeIf { it != com.wisp.app.data.NodeRegionClassifier.REGION_OTHER }
            ?: return candidates.firstOrNull()
        val nodesById = config.nodes.associateBy { it.id }
        return candidates.firstOrNull { id ->
            val node = nodesById[id] ?: return@firstOrNull false
            com.wisp.app.data.NodeRegionClassifier.classify(node.name) == lostRegion
        } ?: candidates.firstOrNull()
    }

    private fun scheduleSceneEvaluation(reason: String) {
        if (networkSceneStore == null || networkEnv == null) return
        sceneEvalJob?.cancel()
        sceneEvalJob = scope.launch {
            delay(350L)
            // Debounce pending work only. Never cancel a kernel transaction in progress.
            sceneEvalJob = null
            evaluateNetworkSceneLocked(reason)
        }
    }

    private fun resolveRouting(
        config: WispConfig, settings: AppSettings, selections: Map<String, String>,
        previous: ActiveSession? = null, updating: Boolean = false,
        remappedNodeIds: Map<String, String> = emptyMap(),
    ): SessionRouting {
        val saved = repository.index.value.profiles.firstOrNull { it.id == config.id }
        val base = if (settings.mode == AppSettings.MODE_DIRECT) settings.lastProxyMode else settings.mode
        val scenes = networkSceneStore?.current() ?: NetworkSceneState()
        return SessionRouting.resolve(
            scenes, if (scenes.enabled) runCatching { networkEnv?.current() }.getOrNull() else null,
            config, Scheme.normalize(saved?.scheme), modeOf(base), selections, previous?.routing,
            if (updating) previous?.profile?.config else null, remappedNodeIds,
        )
    }

    private suspend fun evaluateNetworkSceneLocked(reason: String, restore: Boolean = false) = gate.withLock {
        val session = active ?: return@withLock
        if (_state.value.phase != ConnPhase.CONNECTED || !isEpochCurrent(session.epoch)) return@withLock
        val config = session.profile.config
        val route = try {
            resolveRouting(config, settingsStore.current(), session.routing.baseSelections, session.takeUnless { restore })
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            logStore.add(LogStore.LEVEL_WARN, "读取网络场景失败，已保持原连接")
            return@withLock
        }
        if (!isEpochCurrent(session.epoch) || route == session.routing) return@withLock
        if (!session.routing.needsReload(route, config)) {
            active = session.copy(routing = route)
            _state.update { it.withRouting(route) }
            return@withLock
        }
        val compiled = try {
            route.compile(repository, config, session.profile.manifest, session.effective, session.compiled.slot.alternate())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            logStore.add(LogStore.LEVEL_WARN, "网络场景编译失败（$reason）：${Redactor.sanitize(t.message ?: "")}")
            if (isEpochCurrent(session.epoch)) _state.update { it.copy(banner = "场景未生效，已保持原连接") }
            return@withLock
        }
        when (val ro = applyReload(session, compiled, preserveSessionMemory = true)) {
            is ReloadOutcome.Success -> {
                if (!isEpochCurrent(session.epoch)) return@withLock
                active = session.copy(routing = route, compiled = compiled, warnings = compiled.warnings)
                _state.update {
                    it.withRouting(route, session.effective).copy(appliedPolicy = compiled.appliedPolicy, runtimeWarnings = compiled.warnings)
                }
                recoveryCoordinator?.notifySettingsChanged()
                logStore.add(LogStore.LEVEL_INFO, route.plan.sceneName?.let { "已切换网络场景：$it" } ?: "已恢复默认网络策略")
            }
            is ReloadOutcome.FailedRestored -> {
                _state.update { it.copy(banner = "场景未生效，已保持原连接") }
                logStore.add(LogStore.LEVEL_WARN, "应用网络场景失败，已保持原连接")
            }
            is ReloadOutcome.FailedUnrecoverable -> fullStopUnrecoverable(ro.newReason, ro.restoreReason)
        }
    }

    /** Clears local usage totals and rebases the session tracker so pre-clear bytes are not re-added. */
    fun clearUsage() {
        val now = System.currentTimeMillis()
        usageTracker.endSession()
        usageStore.clearInMemory(now)
        synchronized(appUsageTracker) {
            appUsageTracker.clearUsage(now)
            appUsageStore?.clearInMemory(now)
        }
        scope.launch {
            usageStore.flush()
            appUsageStore?.flush()
            refreshWidgetsNow()
        }
    }

    /** Current active session's resolved target path and runtime context for Site Diagnostics. */
    internal fun activeRoutingContext(): ActiveRoutingContext? {
        val s = _state.value
        val session = active ?: return null
        if (s.phase != ConnPhase.CONNECTED || sessionEpoch != session.epoch) return null
        return ActiveRoutingContext(
            epoch = session.epoch,
            profileId = session.profile.summary.id,
            profileName = session.profile.config.name,
            config = session.compiled.appliedConfig,
            mode = session.mode,
            scheme = session.routing.scheme,
            sceneName = session.routing.plan.sceneName,
            sceneAppOverrides = session.routing.plan.appOverrides,
            selections = session.selections,
            kernelGroups = s.groups,
            effectiveSettings = session.routing.effectiveSettingsFor(session.effective),
            appliedPolicy = s.appliedPolicy ?: session.compiled.appliedPolicy,
        )
    }

    data class ActiveRoutingContext(
        val epoch: Long,
        val profileId: String,
        val profileName: String,
        val config: WispConfig,
        val mode: ProxyMode,
        val scheme: String,
        val sceneName: String?,
        val sceneAppOverrides: Map<String, String>,
        val selections: Map<String, String>,
        val kernelGroups: List<CoreGroup>,
        val effectiveSettings: EffectiveSettings,
        val appliedPolicy: com.wisp.core.policy.EffectivePolicy?,
    )

    /** Node currently carrying proxied traffic, used only when the user runs diagnostics. */
    fun activeProxyForDiagnostics(): ActiveProxy? {
        val s = _state.value
        val session = active ?: return null
        if (s.phase != ConnPhase.CONNECTED) return null
        if (session.mode == ProxyMode.DIRECT) return null
        val config = session.profile.config
        val nodeId = DefaultProxyResolver.resolveNodeDown(config, s.groups, session.selections, config.defaultProxy) ?: return null
        val name = config.nodes.firstOrNull { it.id == nodeId }?.name ?: return null
        return ActiveProxy(nodeId, name)
    }

    private fun modeOf(value: String): ProxyMode = when (value) {
        AppSettings.MODE_GLOBAL -> ProxyMode.GLOBAL
        AppSettings.MODE_DIRECT -> ProxyMode.DIRECT
        else -> ProxyMode.RULE
    }

    private fun isInstalled(pkg: String): Boolean = try {
        app.packageManager.getApplicationInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: Throwable) {
        false
    }

    // ---------------------------------------------------------------- public UI actions

    fun toggleConnection(origin: Origin = Origin.UI) {
        val current = _state.value
        when {
            current.isPaused -> resumeFromPause()
            current.phase == ConnPhase.CONNECTED || current.phase == ConnPhase.CONNECTING -> disconnect()
            else -> requestConnect(origin)
        }
    }

    /** Temporarily pauses proxy interception and schedules automatic reconnection after [durationMs]. */
    fun pauseConnection(durationMs: Long) {
        if (durationMs <= 0L) return
        val current = _state.value
        if (current.phase != ConnPhase.CONNECTED && current.phase != ConnPhase.CONNECTING) return
        clearPauseState(cancelNotification = false)
        val untilMs = networkClock() + durationMs
        val profileName = active?.profile?.config?.name ?: current.runningProfileName
        recoveryCoordinator?.onSessionCancelled()
        endTemporarySession()
        val session = active
        sessionEpoch++
        pendingConnect = null
        serviceAwait?.let { it.deferred.cancel() }
        serviceAwait = null
        val job = transitionJob
        transitionJob = null
        job?.cancel()
        active = null
        session?.timeoutJob?.cancel()
        val svc = session?.service ?: liveService
        speedTester.endSession()
        connections.clear()
        resetToDisconnected(pausedUntilMs = untilMs, pauseProfileName = profileName)
        logStore.add(LogStore.LEVEL_INFO, "已暂停代理 ${PauseDurations.formatRemaining(durationMs)}")
        scheduleCleanup(svc, session, keepPauseNotification = true, pauseUntilMs = untilMs, pauseProfileName = profileName)
        pauseScheduler?.schedule(untilMs)
        pauseJob = scope.launch {
            delay(durationMs)
            onPauseDeadlineReached()
        }
    }

    fun resumeFromPause() {
        if (!_state.value.isPaused) return
        clearPauseState(cancelNotification = true)
        logStore.add(LogStore.LEVEL_INFO, "正在恢复代理连接")
        requestConnect(Origin.UI)
    }

    fun onPauseDeadlineReached() {
        val until = _state.value.pausedUntilMs ?: return
        if (_state.value.phase != ConnPhase.DISCONNECTED) {
            clearPauseState(cancelNotification = false)
            return
        }
        val remaining = until - networkClock()
        if (remaining > 1_000L) {
            pauseJob?.cancel()
            pauseJob = scope.launch {
                delay(remaining)
                onPauseDeadlineReached()
            }
            return
        }
        clearPauseState(cancelNotification = true)
        if (VpnService.prepare(app) != null) {
            logStore.add(LogStore.LEVEL_WARN, "定时恢复需要重新授权 VPN")
            return
        }
        logStore.add(LogStore.LEVEL_INFO, "暂停结束，正在自动恢复连接")
        requestConnect(Origin.UI)
    }

    fun cancelPause() {
        if (!_state.value.isPaused) return
        clearPauseState(cancelNotification = true)
        logStore.add(LogStore.LEVEL_INFO, "已取消定时恢复")
    }

    private fun clearPauseState(cancelNotification: Boolean) {
        pauseJob?.cancel()
        pauseJob = null
        pauseScheduler?.cancel()
        if (_state.value.pausedUntilMs != null) {
            _state.update { it.copy(pausedUntilMs = null, pauseProfileName = null) }
        }
        if (cancelNotification) notifications.cancel()
    }

    fun requestConnect(origin: Origin = Origin.UI) {
        if (_state.value.isPaused) clearPauseState(cancelNotification = true)
        if (_state.value.phase != ConnPhase.DISCONNECTED) return
        if (transitionJob?.isActive == true) return
        transitionJob = scope.launch {
            cleanupJob?.join()
            gate.withLock {
                try {
                    doConnect(origin, skipPrepare = false)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    failConnectMessage(null, t)
                }
            }
        }
    }

    fun onPermissionResult(granted: Boolean) {
        val pending = pendingConnect ?: return
        pendingConnect = null
        if (!granted) {
            logStore.add(LogStore.LEVEL_INFO, "已取消 VPN 授权，未启动服务")
            _state.update { it.copy(error = null, banner = "已取消 VPN 授权，未启动服务") }
            return
        }
        if (VpnService.prepare(app) != null) {
            logStore.add(LogStore.LEVEL_WARN, "系统尚未授予 VPN 权限")
            _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_APP_002)) }
            return
        }
        if (_state.value.phase != ConnPhase.DISCONNECTED || transitionJob?.isActive == true) return
        transitionJob = scope.launch {
            cleanupJob?.join()
            gate.withLock {
                try {
                    doConnect(pending.origin, skipPrepare = true)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    failConnectMessage(null, t)
                }
            }
        }
    }

    fun disconnect() {
        val wasPaused = _state.value.isPaused
        clearPauseState(cancelNotification = wasPaused)
        recoveryCoordinator?.onSessionCancelled()
        endTemporarySession()
        val session = active
        val wasBusy = session != null || _state.value.phase != ConnPhase.DISCONNECTED ||
            pendingConnect != null || transitionJob?.isActive == true
        sessionEpoch++
        pendingConnect = null
        serviceAwait?.let { it.deferred.cancel() }
        serviceAwait = null
        val job = transitionJob
        transitionJob = null
        job?.cancel()
        active = null
        session?.timeoutJob?.cancel()
        val svc = session?.service ?: liveService
        if (_state.value.phase != ConnPhase.DISCONNECTED || wasBusy) {
            resetToDisconnected()
            if (wasBusy) logStore.add(LogStore.LEVEL_INFO, "已断开连接")
        }
        speedTester.endSession()
        connections.clear()
        if (!wasBusy && svc == null) return
        scheduleCleanup(svc, session)
    }

    private fun scheduleCleanup(
        service: WispVpnService?,
        session: ActiveSession?,
        keepPauseNotification: Boolean = false,
        pauseUntilMs: Long? = null,
        pauseProfileName: String? = null,
    ) {
        val job = scope.launch {
            withContext(NonCancellable) {
                gate.withLock {
                    runCatching { bridge.stopClient() }
                    runCatching { bridge.closeService() }
                    runCatching { bridge.closeServer() }
                    val svc = service ?: liveService
                    if (svc != null) {
                        svc.closeTun()
                        svc.shutdownService(cancelNotification = !keepPauseNotification)
                    }
                    if (keepPauseNotification && pauseUntilMs != null && _state.value.pausedUntilMs == pauseUntilMs) {
                        notifications.showPaused(pauseUntilMs, pauseProfileName)
                    }
                    session?.timeoutJob?.cancel()
                }
            }
        }
        cleanupJob = job
    }

    suspend fun disconnectAndWait() {
        disconnect()
        cleanupJob?.join()
    }

    /** Clears the current error panel without touching the connection. */
    fun dismissError() {
        _state.update { if (it.error != null) it.copy(error = null) else it }
    }

    fun setMode(newMode: ProxyMode) {
        scope.launch { handleSetMode(newMode) }
    }

    fun selectProfile(id: String) {
        scope.launch { handleSelectProfile(id) }
    }

    internal suspend fun pickGroupMember(pick: MemberPick): NodePickResult = picks.submit {
        val result = try {
            when {
                transitionJob?.isActive == true || _state.value.phase == ConnPhase.CONNECTING ->
                    NodePickResult.Failed("正在连接或切换，请稍候")
                pick.fromProfileId != pick.profileId -> executeSelectProfile(pick.profileId, pick)
                else -> gate.withLock { selectAndSaveMember(pick) }
            }
        } catch (ce: CancellationException) {
            if (!kotlin.coroutines.coroutineContext.isActive) throw ce
            NodePickResult.Failed("连接已变化，请重试")
        } catch (_: Exception) {
            NodePickResult.Failed("选择未保存，请重试")
        }
        if (result is NodePickResult.Failed) {
            _state.update { it.copy(banner = result.reason) }
        }
        result
    }

    /** Activate the new scheme before publishing it. Keep the previous one if reload fails. */
    fun setScheme(profileId: String, scheme: String) {
        val normalized = Scheme.normalize(scheme)
        scope.launch {
            gate.withLock {
                val index = repository.index.value
                if (index.currentId != profileId) return@withLock
                val saved = index.profiles.firstOrNull { it.id == profileId } ?: return@withLock
                val session = active?.takeIf {
                    it.profile.config.id == profileId && isEpochCurrent(it.epoch) && _state.value.phase == ConnPhase.CONNECTED
                }
                if ((session?.routing?.scheme ?: Scheme.normalize(saved.scheme)) == normalized) return@withLock
                try {
                    if (session?.mode == ProxyMode.GLOBAL) {
                        val route = session.routing.withScheme(normalized)
                        if (!route.plan.hasScene) check(repository.setScheme(profileId, normalized))
                        if (active === session && isEpochCurrent(session.epoch)) {
                            active = session.copy(routing = route)
                            _state.update { it.withRouting(route) }
                        }
                    } else if (session != null) {
                        if (reloadSettingsLocked(session, normalized)) {
                            recoveryCoordinator?.onManualSchemeSelected()
                        }
                    } else {
                        check(repository.setScheme(profileId, normalized))
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    _state.update { it.copy(banner = "未能切换分流方案") }
                    logStore.add(LogStore.LEVEL_WARN, "未能切换分流方案：${Redactor.sanitize(e.message.orEmpty())}")
                }
            }
        }
    }

    /** Called after personal rules, app policies or ad settings are saved. */
    fun markPolicyChanged() {
        // A save during connect/reload must not lose its pending indication to that reload.
        val epoch = sessionEpoch
        scope.launch {
            gate.withLock {
                if (isEpochCurrent(epoch) && _state.value.phase == ConnPhase.CONNECTED && active?.mode == ProxyMode.RULE) {
                    _state.update { it.copy(policyDirty = true) }
                }
            }
        }
    }

    /** Saves and immediately downloads a new or edited custom remote rule-set (keeps cache on failure). */
    suspend fun saveAndUpdateCustomRuleSet(
        profileId: String?,
        ruleSet: com.wisp.core.policy.CustomRuleSet,
        previous: com.wisp.core.policy.CustomRuleSet?,
    ): Pair<Boolean, String?> {
        val svc = customRuleSetService ?: return false to "规则集服务不可用"
        val fetched = when (val res = svc.fetchAndCache(ruleSet, previous)) {
            is com.wisp.app.data.CustomRuleSetService.FetchOutcome.Updated -> res.updated to null
            is com.wisp.app.data.CustomRuleSetService.FetchOutcome.KeptCache -> res.updated to "更新失败，已沿用缓存（${res.reason}）"
            is com.wisp.app.data.CustomRuleSetService.FetchOutcome.Failed -> return false to res.reason
        }
        val outcome = policyCoordinator.upsertCustomRuleSet(profileId, fetched.first, previous)
        if (!outcome.ok) return false to (outcome.message ?: "规则集保存失败")
        return true to fetched.second
    }

    /** Refreshes one or all custom remote rule-sets; keeps prior cache intact when fetch fails. */
    suspend fun refreshCustomRuleSets(
        profileId: String? = null,
        onlyIds: Set<String>? = null,
        onlyAuto: Boolean = false,
    ): Pair<Int, Int> {
        val svc = customRuleSetService ?: return 0 to 0
        val current = repository.exposePolicyStore().customRuleSets()
        val targets = current.filter { rs ->
            (onlyIds == null || rs.id in onlyIds) &&
                (!onlyAuto || (rs.enabled && rs.autoUpdate)) &&
                (profileId == null || rs.profileId == null || rs.profileId == profileId)
        }
        var okCount = 0
        var failCount = 0
        for (rs in targets) {
            when (val res = svc.fetchAndCache(rs)) {
                is com.wisp.app.data.CustomRuleSetService.FetchOutcome.Updated -> {
                    val saved = policyCoordinator.upsertCustomRuleSet(profileId ?: rs.profileId, res.updated, rs)
                    if (saved.ok) okCount++ else failCount++
                }
                is com.wisp.app.data.CustomRuleSetService.FetchOutcome.KeptCache -> {
                    policyCoordinator.upsertCustomRuleSet(profileId ?: rs.profileId, res.updated, rs)
                    failCount++
                }
                is com.wisp.app.data.CustomRuleSetService.FetchOutcome.Failed -> {
                    failCount++
                }
            }
        }
        return okCount to failCount
    }

    suspend fun deleteCustomRuleSet(ruleSetId: String): com.wisp.app.service.policy.PolicyTransactionCoordinator.Outcome {
        val out = policyCoordinator.deleteCustomRuleSet(ruleSetId)
        if (out.ok) customRuleSetService?.deleteCache(ruleSetId)
        return out
    }

    /** Clears a one-shot banner once it has been shown, so activity recreation does not replay it. */
    fun clearBanner() {
        _state.update { if (it.banner == null) it else it.copy(banner = null) }
    }

    // ------------------------------------------------- maintenance / node preferences (PRD §3.5 C)

    private val reminderGate = Mutex()

    private suspend fun evaluateReminders(profileId: String) {
        reminderGate.withLock {
            val prefs = maintenanceStore.get(profileId)
            val summary = repository.index.value.profiles.firstOrNull { it.id == profileId } ?: return@withLock
            if (summary.sourceUrl.isNullOrBlank()) return@withLock
            val previous = maintenanceStore.reminder(profileId)
            val (next, triggers) = ReminderPolicy.evaluate(System.currentTimeMillis(), summary.userinfo, prefs, previous)
            if (next != previous) maintenanceStore.setReminderState(profileId, next)
            triggers.forEach { trigger ->
                runCatching { maintenanceNotifications.notifyReminder(profileId, summary.name, trigger) }
                logStore.add(LogStore.LEVEL_INFO, "订阅提醒：${trigger.message}")
            }
        }
    }

    /** Evaluates thresholds on startup too, since expiry can cross while the app was closed. */
    suspend fun evaluateAllReminders() {
        repository.index.value.profiles.forEach { p ->
            if (!p.sourceUrl.isNullOrBlank()) runCatching { evaluateReminders(p.id) }
        }
    }

    private fun autoResult(profileId: String, result: UpdateUi) {
        _state.update { s ->
            if (profileId !in s.updates && repository.index.value.profiles.none { it.id == profileId }) s
            else if (s.updates[profileId]?.busy == true) s
            else s.copy(updates = s.updates + (profileId to result))
        }
    }

    private fun clearUpdateResult(profileId: String) {
        _state.update { s ->
            val cur = s.updates[profileId]
            if (cur == null || cur.background) s.copy(updates = s.updates - profileId) else s
        }
    }

    /**
     * Background refresh entry (JobService). Serialized with manual updates and deletes; never
     * starts a VPN session. Running current profiles stage one pending revision instead of
     * touching the live session. A generation bump (disable/reschedule/delete) discards late results.
     */
    suspend fun runAutoUpdate(profileId: String) {
        val initial = maintenanceStore.get(profileId)
        if (!initial.enabled) return
        val summary = repository.index.value.profiles.firstOrNull { it.id == profileId } ?: return
        if (summary.sourceUrl.isNullOrBlank()) return
        val generation = maintenanceStore.generation(profileId)
        fun stillWanted(): Boolean =
            maintenanceStore.get(profileId).enabled && (!initial.wifiOnly || isOnWifi(app)) &&
                maintenanceStore.generation(profileId) == generation &&
                repository.index.value.profiles.any { it.id == profileId }

        withContext(Dispatchers.Main.immediate) {
            profileWrites.withLock {
                if (!stillWanted() || _state.value.updates[profileId]?.busy == true) return@withLock
                try {
                    when (val outcome = repository.prepareUpdate(profileId, null)) {
                        is PrepareOutcome.Failed -> {
                            if (!stillWanted()) return@withLock
                            val issue = outcome.errors.firstOrNull()
                            logStore.add(LogStore.LEVEL_WARN, "后台更新失败，保留原配置：${issue?.code ?: "未知错误"}")
                            autoResult(
                                profileId,
                                UpdateUi(
                                    profileId = profileId,
                                    ok = false,
                                    background = true,
                                    error = issue?.let { ErrorCatalog.describe(it.code, it.message) },
                                ),
                            )
                        }
                        is PrepareOutcome.Unchanged -> {
                            if (!stillWanted()) return@withLock
                            gate.withLock {
                                if (stillWanted()) repository.markUnchanged(outcome)
                            }
                            if (stillWanted()) {
                                clearUpdateResult(profileId)
                                evaluateReminders(profileId)
                                logStore.add(LogStore.LEVEL_INFO, "后台更新无变化")
                            }
                        }
                        is PrepareOutcome.Ready -> {
                            val prepared = outcome.prepared
                            try {
                                // Network and validation run outside the gate. Decide stage vs publish only
                                // once a concurrent startup, profile switch or reload has committed.
                                gate.withLock publish@{
                                    if (!stillWanted()) return@publish
                                    val settings = settingsStore.current()
                                    if (!stillWanted()) return@publish
                                    val session = active
                                    val isCurrent = repository.index.value.currentId == profileId
                                    val runningThis = isCurrent && session != null &&
                                        session.profile.summary.id == profileId &&
                                        _state.value.phase != ConnPhase.DISCONNECTED
                                    if (runningThis) {
                                        if (!repository.stagePending(prepared)) {
                                            autoResult(
                                                profileId,
                                                UpdateUi(
                                                    profileId = profileId,
                                                    ok = false,
                                                    background = true,
                                                    error = ErrorCatalog.describe(Codes.E_APP_003, "待应用更新保存失败"),
                                                ),
                                            )
                                            return@publish
                                        }
                                        clearUpdateResult(profileId)
                                        evaluateReminders(profileId)
                                        logStore.add(LogStore.LEVEL_INFO, "后台更新已暂存，等待应用：${prepared.config.name}")
                                    } else {
                                        val previous = repository.loadProfile(profileId, applyPrefs = false)?.config
                                        val sel = reconcileUpdate(prepared.config, settings, previous)
                                        if (!stillWanted()) return@publish
                                        repository.promote(prepared, sel)
                                        migrateRemappedIds(profileId, sel)
                                        if (isCurrent) _state.update { it.copy(missingNodeNotice = sel.missingNodeNotice) }
                                        autoResult(
                                            profileId,
                                            UpdateUi(
                                                profileId = profileId,
                                                ok = true,
                                                background = true,
                                                changes = prepared.changes.takeIf { !it.isEmpty },
                                            ),
                                        )
                                        evaluateReminders(profileId)
                                        logStore.add(LogStore.LEVEL_INFO, "后台更新已生效：${prepared.config.name}")
                                    }
                                }
                            } finally {
                                withContext(NonCancellable) { repository.discardIfUncommitted(prepared) }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logStore.add(LogStore.LEVEL_ERROR, "后台更新失败：${e.javaClass.simpleName}")
                    if (stillWanted()) {
                        autoResult(
                            profileId,
                            UpdateUi(
                                profileId = profileId,
                                ok = false,
                                background = true,
                                error = ErrorCatalog.describe(Codes.E_APP_003, "后台更新未完成，保留原配置"),
                            ),
                        )
                    }
                }
            }
        }
        runCatching { refreshCustomRuleSets(profileId = profileId, onlyAuto = true) }
    }

    /** Saves one profile's auto-update plan, replacing its single scheduled job. */
    suspend fun setAutoUpdate(profileId: String, change: (AutoUpdatePrefs) -> AutoUpdatePrefs): Boolean =
        gate.withLock {
            val summary = repository.index.value.profiles.firstOrNull { it.id == profileId }
            if (summary?.sourceUrl.isNullOrBlank()) return@withLock false
            // Closing the sheet must not cancel a change between storing it and notifying Android.
            val saved = withContext(NonCancellable) {
                autoUpdateScheduler.savePlan(maintenanceStore, profileId, change)
            }
            if (saved == null) {
                logStore.add(LogStore.LEVEL_WARN, "订阅维护设置未生效")
                return@withLock false
            }
            logStore.add(
                LogStore.LEVEL_INFO,
                if (saved.enabled) "已设置自动更新：每 ${saved.intervalHours} 小时" else "已关闭自动更新",
            )
            true
        }

    /** User chooses to apply a staged background update now. Failure keeps the old running config. */
    fun applyPending(profileId: String) {
        scope.launch {
            if (transitionJob?.isActive == true) return@launch
            withContext(Dispatchers.Main.immediate) {
                profileWrites.withLock {
                    gate.withLock {
                        applyPendingLocked(profileId)
                    }
                }
            }
        }
    }

    private suspend fun applyPendingLocked(profileId: String) {
        val payload = repository.loadPending(profileId)
        if (payload == null) {
            repository.clearPending(profileId)
            _state.update { it.copy(banner = "没有可应用的后台更新") }
            return
        }
        val settings = settingsStore.current()
        val eff = SettingsResolver.effectiveSettings(payload.config, settings, ::isInstalled, app.packageName)
        if (eff.perAppMode == PerAppMode.ALLOW && eff.allowPackages.isEmpty()) {
            _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_APP_001)) }
            return
        }
        val previousConfig = repository.loadProfile(profileId, applyPrefs = false)?.config
        val selRes = reconcileUpdate(payload.config, settings, previousConfig)
        val session = active?.takeIf { it.profile.summary.id == profileId }
        if (session == null || _state.value.phase != ConnPhase.CONNECTED) {
            try {
                repository.compileRuntime(
                    payload.config, payload.manifest, ProxyMode.RULE,
                    eff.copy(perAppMode = PerAppMode.ALL), selRes.selections, RuntimeSlot.VERIFY,
                    remappedNodeIds = selRes.remappedNodeIds,
                )
            } catch (t: Throwable) {
                pendingFailed(t)
                return
            }
            if (!repository.promotePending(profileId, payload.pending.revision)) {
                _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_APP_003, "待应用更新未能保存")) }
                return
            }
            migrateRemappedIds(profileId, selRes)
            if (selRes.changed) runCatching { settingsStore.replaceSelections(profileId, selRes.selections) }
            clearUpdateResult(profileId)
            val isCurrent = repository.index.value.currentId == profileId
            _state.update {
                it.copy(
                    banner = if (isCurrent) "已应用更新，下次连接生效" else "已应用更新",
                    missingNodeNotice = if (isCurrent) selRes.missingNodeNotice else it.missingNodeNotice,
                )
            }
            logStore.add(LogStore.LEVEL_INFO, "已应用更新：${payload.config.name}")
            evaluateReminders(profileId)
            return
        }
        val route = resolveRouting(
            payload.config, settings, selRes.selections, session, updating = true, remappedNodeIds = selRes.remappedNodeIds,
        )
        val compiled = try {
            route.compile(
                repository, payload.config, payload.manifest, eff, session.compiled.slot.alternate(),
                remappedNodeIds = selRes.remappedNodeIds,
            )
        } catch (t: Throwable) {
            pendingFailed(t)
            return
        }
        val expected = payload.pending.revision
        when (val ro = applyReload(session, compiled) {
            val ok = repository.promotePending(profileId, expected)
            check(ok) { "待应用更新已失效" }
            migrateRemappedIds(profileId, selRes)
            if (selRes.changed) runCatching { settingsStore.replaceSelections(profileId, selRes.selections) }
        }) {
            ReloadOutcome.Success -> {
                val updated = repository.loadProfile(profileId) ?: session.profile.copy(config = payload.config)
                active = session.copy(
                    profile = updated,
                    effective = eff,
                    routing = route,
                    compiled = compiled,
                    warnings = compiled.warnings,
                )
                _state.update {
                    it.withRouting(route, eff).copy(
                        runningProfileName = updated.config.name,
                        runtimeWarnings = compiled.warnings,
                        appliedPolicy = compiled.appliedPolicy,
                        error = null,
                        policyDirty = false,
                        nodeDirty = false,
                        banner = null,
                        missingNodeNotice = selRes.missingNodeNotice,
                        appPolicyAppliedGen = emptyMap(), rulesAppliedGen = null,
                    )
                }
                groupSelectionCoordinator?.notifySessionChanged()
                recoveryCoordinator?.notifySettingsChanged()
                clearUpdateResult(profileId)
                logStore.add(LogStore.LEVEL_INFO, "已应用更新并重新加载：${updated.config.name}")
                evaluateReminders(profileId)
            }
            is ReloadOutcome.FailedRestored -> {
                _state.update {
                    it.copy(
                        error = ErrorCatalog.describe(Codes.E_CORE_006, ro.reason),
                        banner = "应用待更新失败，已恢复当前配置",
                    )
                }
                logStore.add(LogStore.LEVEL_WARN, "应用待更新失败，仍使用当前配置：${Redactor.sanitize(ro.reason)}")
            }
            is ReloadOutcome.FailedUnrecoverable -> fullStopUnrecoverable(ro.newReason, ro.restoreReason)
        }
    }

    private fun pendingFailed(t: Throwable) {
        _state.update {
            it.copy(
                error = ErrorCatalog.describe(Codes.E_CORE_002, t.message),
                banner = "待应用更新校验失败，仍使用当前配置",
            )
        }
        logStore.add(LogStore.LEVEL_WARN, "待应用更新校验失败：${Redactor.sanitize(t.message ?: t.javaClass.simpleName)}")
    }

    /** Drops the staged background update without touching the running session. */
    fun discardPending(profileId: String) {
        scope.launch {
            profileWrites.withLock {
                if (repository.clearPending(profileId)) {
                    _state.update { it.copy(banner = "已忽略更新") }
                    logStore.add(LogStore.LEVEL_INFO, "已忽略待应用更新")
                }
            }
        }
    }

    /**
     * Saves local node markings (alias / favorite / pinned / local edit). Preferences never modify
     * the stored subscription text or revision; aliases refresh display immediately, while local
     * parameter edits on the running profile need a reload (never silently reconnect).
     */
    // Apply field changes to the latest preference, not a stale copy held by the sheet.
    suspend fun saveNodePref(profileId: String, nodeId: String, change: (NodePref) -> NodePref): Boolean = gate.withLock {
        val old = nodePrefs.pref(profileId, nodeId)
        if (!nodePrefs.setPref(profileId, nodeId, change(old))) return@withLock false
        repository.refreshEffective()
        val applied = nodePrefs.pref(profileId, nodeId)
        val session = active
        val effective = repository.currentConfig.value
        if (session != null && session.profile.summary.id == profileId && effective != null) {
            active = session.copy(profile = session.profile.copy(config = effective))
        }
        if (old.edit != applied.edit && _state.value.phase == ConnPhase.CONNECTED &&
            _state.value.runningProfileId == profileId
        ) {
            _state.update { it.copy(nodeDirty = true, banner = "节点参数已保存，重新加载后生效") }
            logStore.add(LogStore.LEVEL_INFO, "节点参数已保存，重新加载后生效")
        }
        true
    }

    fun selectGroupMember(
        profileId: String,
        groupId: String,
        memberId: String,
        node: com.wisp.core.model.Node?,
        requireDefault: Boolean,
    ) {
        val pick = MemberPick(profileId, groupId, memberId, node?.let(::nodeParamHash), requireDefault)
        scope.launch { pickGroupMember(pick) }
    }

    fun closeConnection(id: String) {
        scope.launch {
            try {
                bridge.closeConnection(id)
                logStore.add(LogStore.LEVEL_INFO, "已请求关闭连接")
            } catch (t: Throwable) {
                logStore.add(LogStore.LEVEL_WARN, "关闭连接失败：${t.message ?: "未知错误"}")
                _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_007, t.message)) }
            }
        }
    }

    /** Batch-closes multiple active connections (e.g. after switching an app's routing rule). */
    fun closeConnections(targets: List<ConnectionUi>, label: String? = null) {
        val epoch = active?.epoch ?: return
        scope.launch {
            if (!isEpochCurrent(epoch)) return@launch
            val ids = connections.liveIdsFor(targets)
            val sent = if (ids.isEmpty()) 0 else bridge.closeBatch(ids)
            if (!isEpochCurrent(epoch)) return@launch
            val msg = when {
                ids.isEmpty() -> "所选连接已结束"
                sent == 0 -> "未能断开所选连接"
                sent < ids.size -> "已请求断开 $sent/${ids.size} 条连接"
                label.isNullOrBlank() -> "已请求断开 $sent 条连接"
                else -> "已请求断开 $label 的 $sent 条连接"
            }
            logStore.add(if (sent < ids.size) LogStore.LEVEL_WARN else LogStore.LEVEL_INFO, msg)
            _state.update { it.copy(banner = msg) }
        }
    }

    fun clearLogs() {
        logStore.clear()
        scope.launch { runCatching { bridge.clearLogs() } }
    }

    fun testNodes(nodeIds: List<String>? = null) {
        scope.launch {
            if (_state.value.phase != ConnPhase.CONNECTED) {
                logStore.add(LogStore.LEVEL_WARN, "测速不可用：尚未连接")
                _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_004)) }
                return@launch
            }
            val ids = nodeIds ?: repository.currentConfig.value?.nodes?.map { it.id }.orEmpty()
            if (ids.isNotEmpty()) speedTester.testNodes(ids)
        }
    }

    /** Serialize local network edits with scene switches. Persist only after a successful reload. */
    internal suspend fun saveNetworkSettings(edit: (AppSettings) -> AppSettings): String? = scope.async {
        try {
            gate.withLock {
                val current = settingsStore.current()
                val next = edit(current)
                if (next == current) return@withLock null
                val session = active
                when {
                    transitionJob?.isActive == true -> "连接正在切换，请稍后重试"
                    session == null && _state.value.phase == ConnPhase.DISCONNECTED -> {
                        settingsStore.commitNetwork(next)
                        null
                    }
                    session == null || !isEpochCurrent(session.epoch) || _state.value.phase != ConnPhase.CONNECTED ->
                        "连接正在切换，请稍后重试"
                    reloadSettingsLocked(session, settings = next) { settingsStore.commitNetwork(next) } -> null
                    else -> "应用失败，未保存本次修改"
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            "无法保存网络设置，请重试"
        }
    }.await()

    fun reapplySettings() {
        if (_state.value.phase != ConnPhase.CONNECTED) return
        if (transitionJob?.isActive == true) return
        transitionJob = scope.launch {
            cleanupJob?.join()
            gate.withLock {
                val session = active
                if (session == null || _state.value.phase != ConnPhase.CONNECTED || sessionEpoch != session.epoch) return@withLock
                reloadSettingsLocked(session)
            }
        }
    }

    private suspend fun reloadSettingsLocked(
        session: ActiveSession,
        scheme: String? = null,
        settings: AppSettings? = null,
        commit: suspend () -> Unit = {},
    ): Boolean {
        val desired = settings ?: settingsStore.current()
        val eff = SettingsResolver.effectiveSettings(session.profile.config, desired, ::isInstalled, app.packageName)
        if (eff.perAppMode == PerAppMode.ALLOW && eff.allowPackages.isEmpty()) {
            _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_APP_001)) }
            logStore.add(LogStore.LEVEL_WARN, "未能应用设置：仅代理模式没有有效应用")
            return false
        }
        val route = scheme?.let { session.routing.withScheme(it) } ?: session.routing
        val compiled = try {
            route.compile(repository, session.profile.config, session.profile.manifest, eff, session.compiled.slot.alternate())
        } catch (t: Throwable) {
            _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_002, t.message)) }
            return false
        }
        val outcome = applyReload(session, compiled) {
            if (scheme != null && !session.routing.plan.hasScene) check(repository.setScheme(session.profile.config.id, scheme)) { "配置已移除" }
            commit()
        }
        when (outcome) {
            is ReloadOutcome.Success -> {
                active = session.copy(routing = route, effective = eff, compiled = compiled, warnings = compiled.warnings)
                _state.update {
                    it.withRouting(route, eff).copy(
                        appliedPolicy = compiled.appliedPolicy,
                        runtimeWarnings = compiled.warnings,
                        error = null,
                        policyDirty = false,
                        nodeDirty = false,
                        banner = null,
                        appPolicyAppliedGen = emptyMap(), rulesAppliedGen = null,
                    )
                }
                logStore.add(LogStore.LEVEL_INFO, "已应用新设置并重载内核")
            }
            is ReloadOutcome.FailedRestored -> {
                _state.update {
                    it.copy(
                        error = ErrorCatalog.describe(Codes.E_CORE_006, outcome.reason),
                        banner = "应用设置失败，已保持原设置继续运行",
                    )
                }
                logStore.add(LogStore.LEVEL_WARN, "应用设置失败，已恢复原运行配置：${Redactor.sanitize(outcome.reason)}")
            }
            is ReloadOutcome.FailedUnrecoverable -> fullStopUnrecoverable(outcome.newReason, outcome.restoreReason)
        }
        return outcome is ReloadOutcome.Success
    }

    suspend fun updateProfile(id: String, replacementText: String?): ImportReport =
        changeProfile { repository.prepareUpdate(id, replacementText) }

    fun updateProfileFromUi(id: String) = startRefresh(id, resourceRetry = false)

    fun retryResourcesFromUi(id: String) = startRefresh(id, resourceRetry = true)

    // The operation belongs to the profile, not to whichever tab started it.
    private fun startRefresh(id: String, resourceRetry: Boolean) {
        scope.launch {
            if (_state.value.updates[id]?.busy == true) return@launch
            val pending = UpdateUi(id, busy = true, resourceRetry = resourceRetry)
            _state.update { it.copy(updates = it.updates + (id to pending)) }
            val report = changeProfile {
                if (resourceRetry) repository.retryResources(id) else repository.prepareUpdate(id, null, applyIfPending = true)
            }
            val issue = report.errors.firstOrNull()
            val partial = report.ok && ImportOutcomeMapper.map(report).resourceIssues.isNotEmpty()
            val result = pending.copy(
                busy = false,
                ok = report.ok && !(resourceRetry && partial),
                partial = partial,
                error = issue?.let { ErrorCatalog.describe(it.code, it.message) },
                changes = if (report.ok && !resourceRetry) report.changes.takeIf { !it.isEmpty } else null,
            )
            _state.update { if (it.updates[id] === pending) it.copy(updates = it.updates + (id to result)) else it }
            if (result.ok == true) {
                if (!resourceRetry) runCatching { evaluateReminders(id) }
                delay(2_500L)
                _state.update { if (it.updates[id] === result) it.copy(updates = it.updates - id) else it }
            }
        }
    }

    suspend fun importProfile(
        text: String,
        name: String?,
        sourceUrl: String?,
        userinfo: SubscriptionUserinfo? = null,
        refreshUserinfo: Boolean = false,
    ): ImportReport =
        changeProfile { repository.prepareNew(text, name, sourceUrl, userinfo, refreshUserinfo) }

    private suspend fun changeProfile(prepare: suspend () -> PrepareOutcome): ImportReport =
        withContext(Dispatchers.Main.immediate) {
            profileWrites.withLock {
                try {
                    when (val outcome = prepare()) {
                        is PrepareOutcome.Failed -> ImportReport(false, warnings = outcome.warnings, errors = outcome.errors)
                        is PrepareOutcome.Unchanged -> {
                            gate.withLock { repository.markUnchanged(outcome) }
                            ImportReport(true, profileId = outcome.profileId, warnings = outcome.warnings)
                        }
                        is PrepareOutcome.Ready -> {
                            val candidate = outcome.prepared
                            try {
                                // Do not cancel between switching the running service and publishing its revision.
                                gate.withLock { withContext(NonCancellable) { commitProfile(candidate) } }
                            } finally {
                                withContext(NonCancellable) { repository.discardIfUncommitted(candidate) }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logStore.add(LogStore.LEVEL_ERROR, "配置提交失败：${e.javaClass.simpleName}")
                    ImportReport(false, errors = listOf(Diagnostic(Codes.E_APP_003, "storage", "配置未提交，保留原版本", Diagnostic.SEV_ERROR)))
                }
            }
        }

    // Parameter comparison can involve hundreds of nodes. Keep it off the UI thread.
    private suspend fun reconcileUpdate(next: WispConfig, settings: AppSettings, previous: WispConfig?) =
        withContext(Dispatchers.Default) {
            SettingsResolver.cleanSelections(
                next,
                settings.savedSelections[next.id].orEmpty(),
                previous,
                preferredFallback = fallbackPickerFor(next.id),
            )
        }

    // Only migrate once the new revision has been committed, never while staging or validating it.
    private suspend fun migrateRemappedIds(id: String, selection: SelectionResult) {
        val remap = selection.remappedNodeIds
        if (remap.isEmpty()) return
        val prefs = runCatching { nodePrefs.migrateNodeIds(id, remap) }
        val strategy = runCatching { groupStrategyStore?.migrateNodeIds(id, remap) }
        val policy = runCatching { repository.exposePolicyStore().migrateNodeIds(id, remap) }
        val quality = runCatching { nodeQualityStore?.migrateNodeIds(id, remap) ?: true }
        val scenes = runCatching { networkSceneStore?.migrateNodeIds(id, remap) ?: true }
        val refreshed = runCatching { if (repository.index.value.currentId == id) repository.refreshEffective() }
        if (strategy.isFailure || refreshed.isFailure || listOf(prefs, policy, quality, scenes).any { !it.getOrDefault(false) }) {
            logStore.add(LogStore.LEVEL_WARN, "配置已更新，部分节点偏好未能迁移")
        }
    }

    private suspend fun commitProfile(prepared: PreparedProfile): ImportReport {
        val id = prepared.profileId
        // Group choices can change while a subscription downloads. Read them under the commit gate.
        val settings = settingsStore.current()
        val previousConfig = repository.loadProfile(id, applyPrefs = false)?.config
        val sel = reconcileUpdate(prepared.config, settings, previousConfig)
        val report = repository.reportFor(prepared).copy(warnings = prepared.warnings + sel.warnings.map {
            Diagnostic(Codes.W_IMPORT_SELECTION_INVALID, "groups", it)
        })
        val session = active
        if (session == null || session.profile.summary.id != id) {
            repository.promote(prepared, sel)
            migrateRemappedIds(id, sel)
            if (repository.index.value.currentId == id) {
                _state.update { it.copy(missingNodeNotice = sel.missingNodeNotice) }
            }
            logStore.add(LogStore.LEVEL_INFO, "已保存配置：${prepared.config.name}")
            return report
        }
        fun failure(code: String, message: String): ImportReport {
            val diagnostic = Diagnostic(code, "runtime", Redactor.sanitize(message), Diagnostic.SEV_ERROR)
            logStore.add(LogStore.LEVEL_ERROR, diagnostic.message)
            return report.copy(ok = false, errors = listOf(diagnostic))
        }
        val eff = SettingsResolver.effectiveSettings(prepared.config, settings, ::isInstalled, app.packageName)
        if (eff.perAppMode == PerAppMode.ALLOW && eff.allowPackages.isEmpty()) {
            return failure(Codes.E_APP_001, "没有有效的所选应用，未更新运行配置")
        }
        val route = resolveRouting(
            prepared.config, settings, sel.selections, session, updating = true, remappedNodeIds = sel.remappedNodeIds,
        )
        val compiled = try {
            route.compile(
                repository, prepared.config, prepared.manifest, eff, session.compiled.slot.alternate(),
                remappedNodeIds = sel.remappedNodeIds,
            )
        } catch (e: Exception) {
            return failure(Codes.E_CORE_002, "配置编译失败，已保留旧版本")
        }
        val result = try {
            applyReload(session, compiled) {
                repository.promote(prepared, sel)
                migrateRemappedIds(id, sel)
            }
        } catch (_: CancellationException) {
            return if (repository.isCommitted(prepared)) report else failure(Codes.E_CORE_006, "连接已结束，未更新配置")
        }
        return when (result) {
            ReloadOutcome.Success -> {
                active = session.copy(
                    profile = CurrentProfile(summaryFor(prepared), prepared.config.withNodePrefs(nodePrefs.prefsFor(id)), prepared.manifest),
                    effective = eff, routing = route, compiled = compiled, warnings = compiled.warnings,
                )
                _state.update { it.withRouting(route, eff).copy(
                    runningProfileName = prepared.config.name, runtimeWarnings = compiled.warnings,
                    appliedPolicy = compiled.appliedPolicy,
                    error = null,
                    policyDirty = false, nodeDirty = false,
                    banner = null,
                    missingNodeNotice = sel.missingNodeNotice,
                    appPolicyAppliedGen = emptyMap(), rulesAppliedGen = null,
                ) }
                groupSelectionCoordinator?.notifySessionChanged()
                recoveryCoordinator?.notifySettingsChanged()
                logStore.add(LogStore.LEVEL_INFO, "当前配置已更新并生效：${prepared.config.name}")
                report
            }
            is ReloadOutcome.FailedRestored -> failure(Codes.E_CORE_006, "配置更新失败，已恢复旧版本：${result.reason}")
            is ReloadOutcome.FailedUnrecoverable -> {
                fullStopUnrecoverable(result.newReason, result.restoreReason)
                failure(Codes.E_APP_004, "配置更新和旧版本恢复均失败：${result.newReason}；${result.restoreReason}")
            }
        }
    }

    suspend fun renameProfile(id: String, newName: String): Boolean = profileWrites.withLock {
        gate.withLock {
            val ok = repository.renameProfile(id, newName)
            if (ok) {
                active?.takeIf { it.profile.summary.id == id }?.let { session ->
                    val name = repository.currentConfig.value?.name ?: newName
                    active = session.copy(profile = session.profile.copy(config = session.profile.config.copy(name = name)))
                    _state.update { it.copy(runningProfileName = name) }
                }
                logStore.add(LogStore.LEVEL_INFO, "配置已重命名")
            }
            ok
        }
    }

    suspend fun deleteProfile(id: String): String? = profileWrites.withLock {
        if (repository.index.value.currentId == id) disconnectAndWait()
        gate.withLock {
            check(active?.profile?.summary?.id != id) { "配置正在使用中" }
            val removedSets = repository.exposePolicyStore().customRuleSets().filter { it.profileId == id }
            val next = repository.deleteProfile(id)
            runCatching { removedSets.forEach { customRuleSetService?.deleteCache(it.id) } }
            runCatching { groupStrategyStore?.clearForProfile(id) }
            runCatching { temporaryRuleStore?.clearForProfile(id) }
            runCatching { nodeQualityStore?.clearProfile(id) }
            val prefs = maintenanceStore.get(id)
            if (prefs.jobId != 0) runCatching { autoUpdateScheduler.cancel(prefs.jobId) }
            runCatching { maintenanceStore.removeProfile(id) }
            _state.update { it.copy(banner = "配置已删除", updates = it.updates - id) }
            logStore.add(LogStore.LEVEL_INFO, "已删除配置")
            next
        }
    }

    // ----------------------------------------------------------- service callbacks

    fun onServiceCreated(service: WispVpnService) {
        liveService = service
    }

    fun onServiceStartRequested(service: WispVpnService, epoch: Long): Boolean {
        val session = active
        if (session == null || session.epoch != epoch || _state.value.phase != ConnPhase.CONNECTING) {
            return false
        }
        val await = serviceAwait
        if (await == null || await.epoch != epoch) return false
        liveService = service
        session.service = service
        try {
            service.startForegroundSafe(notifications.buildConnecting())
        } catch (e: Exception) {
            await.deferred.completeExceptionally(IllegalStateException("无法启动 VPN 前台服务", e))
            return false
        }
        await.deferred.complete(service)
        return true
    }

    fun onServiceDestroyed(service: WispVpnService) {
        if (liveService === service) liveService = null
        val session = active
        if (session == null || session.service !== service) return
        session.service = null
        if (sessionEpoch == session.epoch) {
            scope.launch { if (active === session) handleServiceLost() }
        }
    }

    fun onSystemRevoked(service: WispVpnService) {
        scope.launch { if (active?.service === service) handleRevoke() }
    }

    private fun handleRevoke() {
        recoveryCoordinator?.onSessionCancelled()
        endTemporarySession()
        val session = active ?: return
        sessionEpoch++
        pendingConnect = null
        serviceAwait?.let { it.deferred.cancel() }
        serviceAwait = null
        val job = transitionJob
        transitionJob = null
        job?.cancel()
        active = null
        session.timeoutJob?.cancel()
        speedTester.endSession()
        connections.clear()
        resetToDisconnected(
            error = UiError("", "系统已撤销 VPN 授权", "连接已停止；再次连接时系统会重新询问授权。"),
        )
        logStore.add(LogStore.LEVEL_WARN, "系统撤销了 VPN 授权，连接已停止")
        scheduleCleanup(session.service, session)
    }

    private suspend fun handleServiceLost() {
        recoveryCoordinator?.onSessionCancelled()
        endTemporarySession()
        val session = active ?: return
        sessionEpoch++
        active = null
        transitionJob?.cancel()
        transitionJob = null
        session.timeoutJob?.cancel()
        speedTester.endSession()
        connections.clear()
        resetToDisconnected(error = ErrorCatalog.describe(Codes.E_CORE_001, "VPN 服务被系统停止"))
        logStore.add(LogStore.LEVEL_WARN, "VPN 服务被系统停止，连接已断开")
        cleanupJob?.join()
        scheduleCleanup(null, session)
    }

    // ------------------------------------------------------------- connect internal

    private suspend fun doConnect(origin: Origin, skipPrepare: Boolean) {
        if (_state.value.phase != ConnPhase.DISCONNECTED || active != null) return
        val settings = settingsStore.current()
        val selectedMode = modeOf(settings.mode)
        val comingFromDirect = selectedMode == ProxyMode.DIRECT
        val effectiveMode = if (comingFromDirect) modeOf(settings.lastProxyMode) else selectedMode

        var profile = repository.loadCurrent()
        if (profile == null) {
            _state.update {
                it.copy(error = UiError(Codes.E_APP_003, "还没有可用配置", "请先在“配置”页导入订阅、分享链接或文件。"))
            }
            return
        }
        // A staged background update is re-validated here and committed only after the kernel starts,
        // so a failed start keeps the old revision intact.
        var pendingRevision: String? = null
        var pendingSelection: SelectionResult? = null
        val pending = profile.summary.pendingUpdate
        if (pending != null) {
            val payload = repository.loadPending(profile.summary.id)
            if (payload == null) {
                repository.clearPending(profile.summary.id, pending.revision)
                logStore.add(LogStore.LEVEL_WARN, "待应用更新已失效，继续使用当前配置")
            } else {
                val previous = repository.loadProfile(profile.summary.id, applyPrefs = false)?.config
                val candSel = reconcileUpdate(payload.config, settings, previous)
                val candidate = payload.config.withNodePrefs(nodePrefs.prefsFor(profile.summary.id).remapPrefs(candSel.remappedNodeIds))
                val candEff = SettingsResolver.effectiveSettings(candidate, settings, ::isInstalled, app.packageName)
                if (candEff.perAppMode == PerAppMode.ALLOW && candEff.allowPackages.isEmpty()) {
                    // A device preference is not a broken subscription; retain the staged update.
                    failConnectMessage(ErrorCatalog.describe(Codes.E_APP_001, "仅代理所选应用列表经筛选后为空"), null)
                    return
                }
                val compiledOk = try {
                    repository.compileRuntime(
                        candidate, payload.manifest, effectiveMode, candEff, candSel.selections,
                        remappedNodeIds = candSel.remappedNodeIds,
                    )
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (compiledOk) {
                    profile = CurrentProfile(profile.summary, candidate, payload.manifest)
                    pendingRevision = pending.revision
                    pendingSelection = candSel
                } else {
                    repository.clearPending(profile.summary.id, pending.revision)
                    logStore.add(LogStore.LEVEL_WARN, "待应用更新未通过校验，已忽略并继续使用当前配置")
                }
            }
        }
        val selRes = pendingSelection ?: SettingsResolver.cleanSelections(profile.config, settings.savedSelections[profile.summary.id].orEmpty())
        val eff = SettingsResolver.effectiveSettings(profile.config, settings, ::isInstalled, app.packageName)
        if (eff.perAppMode == PerAppMode.ALLOW && eff.allowPackages.isEmpty()) {
            failConnectMessage(ErrorCatalog.describe(Codes.E_APP_001, "仅代理所选应用列表经筛选后为空"), null)
            return
        }
        if (!skipPrepare) {
            val prepareIntent = VpnService.prepare(app)
            if (prepareIntent != null) {
                pendingConnect = PendingConnect(origin)
                logStore.add(LogStore.LEVEL_INFO, "等待 VPN 授权")
                _emitPermission(prepareIntent)
                return
            }
        }
        temporaryRuleStore?.beginVpnSession("vpn-${sessionEpoch + 1}")
        val route = resolveRouting(profile.config, settings, selRes.selections, remappedNodeIds = selRes.remappedNodeIds)
        val compiled = try {
            route.compile(repository, profile.config, profile.manifest, eff, remappedNodeIds = selRes.remappedNodeIds)
        } catch (t: Throwable) {
            failConnectMessage(ErrorCatalog.describe(Codes.E_CORE_002, t.message), t)
            return
        }
        startSession(profile, route, eff, selRes, compiled, effectiveMode, comingFromDirect, pendingRevision)
    }

    private fun _emitPermission(intent: Intent) {
        val emitted = _permissionRequests.tryEmit(intent)
        if (!emitted) {
            scope.launch { _permissionRequests.emit(intent) }
        }
    }

    private suspend fun startSession(
        profile: CurrentProfile,
        route: SessionRouting,
        eff: EffectiveSettings,
        selection: SelectionResult,
        compiled: CompiledRuntime,
        baseMode: ProxyMode,
        comingFromDirect: Boolean,
        pendingRevision: String? = null,
    ) {
        val mode = route.mode
        val selections = selection.selections
        var appliedProfile = profile
        val epoch = ++sessionEpoch
        val session = ActiveSession(
            epoch = epoch,
            routing = route,
            profile = appliedProfile,
            effective = eff,
            compiled = compiled,
            warnings = compiled.warnings,
        )
        active = session
        pendingConnect = null
        speedTester.beginSession()
        connections.clear()
        clearTraffic()
        _state.update {
            it.copy(
                phase = ConnPhase.CONNECTING,
                activeMode = mode,
                appliedEffective = route.effectiveSettingsFor(eff),
                runningProfileId = profile.summary.id,
                runningProfileName = profile.config.name,
                groups = emptyList(),
                outbounds = emptyList(),
                runtimeWarnings = compiled.warnings,
                startedAtMs = null,
                error = null,
                banner = null,
                appliedPolicy = compiled.appliedPolicy,
                appPolicyAppliedGen = emptyMap(), rulesAppliedGen = null,
            )
        }
        logStore.add(LogStore.LEVEL_INFO, "开始连接：${profile.config.name}（${mode.label()}模式）")
        compiled.warnings.forEach { logStore.add(LogStore.LEVEL_WARN, "${it.code} ${it.message}") }
        val timeoutJob = scope.launch {
            delay(15_000L)
            onConnectTimeout(epoch)
        }
        session.timeoutJob = timeoutJob
        try {
            repository.writeRuntimeFiles(compiled)
            ensureEpoch(epoch)
            bridge.checkConfig(compiled.configJson)
            ensureEpoch(epoch)
            val await = ServiceAwait(epoch, CompletableDeferred())
            serviceAwait = await
            val intent = Intent(app, WispVpnService::class.java)
                .setAction(WispVpnService.ACTION_START)
                .putExtra(WispVpnService.EXTRA_EPOCH, epoch)
            try {
                ContextCompat.startForegroundService(app, intent)
            } catch (t: Throwable) {
                throw IllegalStateException("无法启动前台服务：${t.message ?: t.javaClass.simpleName}", t)
            }
            val service = withTimeoutOrNull(4_000L) { await.deferred.await() }
                ?: throw IllegalStateException("VPN 服务未在预期时间内启动")
            ensureEpoch(epoch)
            bridge.ensureSetup()
            ensureEpoch(epoch)
            val platform = PlatformBridge(
                context = app,
                vpn = service,
                attachTun = { pfd ->
                    val current = serviceForEpoch(epoch)
                    if (current == null) {
                        pfd.close()
                        throw StaleSessionException()
                    }
                    current.attachTun(pfd)
                },
                protectHandler = { fd -> serviceForEpoch(epoch)?.protectFd(fd) ?: false },
            )
            bridge.startServer(
                platform,
                onStop = { scope.launch { if (isEpochCurrent(epoch)) disconnect() } },
                onDebug = { logStore.add(LogStore.LEVEL_DEBUG, "内核：$it") },
            )
            ensureEpoch(epoch)
            bridge.startOrReloadService(compiled.configJson)
            ensureEpoch(epoch)
            timeoutJob.cancel()
            session.timeoutJob = null
            if (pendingRevision != null) {
                val promoted = withContext(NonCancellable) {
                    val id = appliedProfile.summary.id
                    repository.promotePending(id, pendingRevision).also { ok ->
                        if (ok) {
                            migrateRemappedIds(id, selection)
                            if (selection.changed) runCatching { settingsStore.replaceSelections(id, selections) }
                        }
                    }
                }
                if (!promoted) throw IllegalStateException("待应用更新保存失败")
                appliedProfile = repository.loadProfile(appliedProfile.summary.id) ?: appliedProfile
                if (active === session) active = session.copy(profile = appliedProfile)
                logStore.add(LogStore.LEVEL_INFO, "连接时已应用更新：${appliedProfile.config.name}")
            }
            // Do not erase choices from the last good revision on permission denial or failed start.
            if (pendingRevision == null && selection.changed) runCatching { settingsStore.replaceSelections(appliedProfile.summary.id, selections) }
            if (comingFromDirect) {
                settingsStore.setMode(baseMode.name.lowercase())
            }
            runCatching { settingsStore.setStartNotice(null) }
            ensureEpoch(epoch)
            _state.update {
                it.withRouting(route, eff).copy(
                    phase = ConnPhase.CONNECTED,
                    mode = baseMode,
                    recovery = if (recoveryCoordinator == null) it.recovery else it.recovery.copy(phase = RecoveryPhase.CONFIRMING),
                    runningProfileName = appliedProfile.config.name,
                    missingNodeNotice = if (pendingRevision != null) selection.missingNodeNotice else it.missingNodeNotice,
                    startedAtMs = System.currentTimeMillis(),
                    error = null,
                    policyDirty = false,
                    nodeDirty = false,
                    appliedPolicy = compiled.appliedPolicy,
                )
            }
            logStore.add(LogStore.LEVEL_INFO, "已连接：${appliedProfile.config.name}（${mode.label()}模式）")
            bridge.startClient()
        } catch (ce: CancellationException) {
            timeoutJob.cancel()
            withContext(NonCancellable) { cleanupFailedStart(session, null) }
            throw ce
        } catch (t: Throwable) {
            timeoutJob.cancel()
            session.timeoutJob = null
            if (!isEpochCurrent(epoch)) {
                withContext(NonCancellable) { cleanupFailedStart(session, null) }
                return
            }
            val code = mapStartErrorCode(t)
            logStore.add(LogStore.LEVEL_ERROR, "连接失败（$code）：${Redactor.sanitize(t.message ?: t.javaClass.simpleName)}")
            withContext(NonCancellable) {
                cleanupFailedStart(session, ErrorCatalog.describe(code, t.message))
            }
        }
    }

    private fun ensureEpoch(epoch: Long) {
        if (!isEpochCurrent(epoch)) throw StaleSessionException()
    }

    private fun isEpochCurrent(epoch: Long): Boolean {
        val session = active
        return sessionEpoch == epoch && session != null && session.epoch == epoch
    }

    private fun serviceForEpoch(epoch: Long): WispVpnService? {
        val session = active
        return if (session != null && session.epoch == epoch) session.service else null
    }

    private fun mapStartErrorCode(t: Throwable): String {
        val raw = (t.message ?: "") + " " + (t.cause?.message ?: "")
        return when {
            raw.contains("E-APP-001") -> Codes.E_APP_001
            raw.contains("E-APP-002") -> Codes.E_APP_002
            raw.contains("待应用更新") -> Codes.E_APP_003
            raw.contains("missing vpn permission") -> Codes.E_APP_002
            raw.contains("tun", ignoreCase = true) || raw.contains("establish", ignoreCase = true) ||
                raw.contains("TUN", ignoreCase = false) || raw.contains("permission denied", ignoreCase = true) -> Codes.E_CORE_003
            raw.contains("decode config", ignoreCase = true) || raw.contains("parse", ignoreCase = true) ||
                raw.contains("unknown field", ignoreCase = true) || raw.contains("invalid", ignoreCase = true) -> Codes.E_CORE_002
            else -> Codes.E_CORE_001
        }
    }

    private suspend fun onConnectTimeout(epoch: Long) {
        if (!isEpochCurrent(epoch) || _state.value.phase != ConnPhase.CONNECTING) return
        endTemporarySession()
        val session = active ?: return
        sessionEpoch++
        active = null
        serviceAwait?.let { it.deferred.cancel() }
        serviceAwait = null
        val job = transitionJob
        transitionJob = null
        job?.cancel()
        session.timeoutJob?.cancel()
        speedTester.endSession()
        connections.clear()
        resetToDisconnected(error = ErrorCatalog.describe(Codes.E_CORE_005))
        logStore.add(LogStore.LEVEL_ERROR, "连接超时（E-CORE-005）：15 秒内未完成就绪")
        val svc = session.service ?: liveService
        scheduleCleanup(svc, session)
    }

    private suspend fun cleanupFailedStart(session: ActiveSession, error: UiError?) {
        val stale = !isEpochCurrent(session.epoch)
        if (!stale) endTemporarySession()
        session.timeoutJob?.cancel()
        if (serviceAwait?.epoch == session.epoch) serviceAwait = null
        if (!stale) active = null
        runCatching { bridge.stopClient() }
        runCatching { bridge.closeService() }
        runCatching { bridge.closeServer() }
        val svc = session.service
        if (svc != null) {
            withContext(Dispatchers.Main.immediate) {
                svc.closeTun()
                svc.shutdownService()
            }
        }
        speedTester.endSession()
        connections.clear()
        if (!stale) {
            resetToDisconnected(error = error)
        }
    }

    private fun failConnectMessage(error: UiError?, t: Throwable?) {
        endTemporarySession()
        if (t != null) logStore.add(LogStore.LEVEL_ERROR, "连接失败：${Redactor.sanitize(t.message ?: t.javaClass.simpleName)}")
        active = null
        _state.update {
            it.copy(
                phase = ConnPhase.DISCONNECTED,
                activeMode = null,
                runningProfileId = null,
                runningProfileName = null,
                groups = emptyList(),
                outbounds = emptyList(),
                startedAtMs = null,
                appliedEffective = null,
                appliedPolicy = null,
                error = error,
            )
        }
    }

    private fun resetToDisconnected(
        error: UiError? = null,
        banner: String? = null,
        pausedUntilMs: Long? = null,
        pauseProfileName: String? = null,
    ) {
        val s = _state.value
        settleUsage()
        clearTraffic()
        _state.value = RunState(
            phase = ConnPhase.DISCONNECTED,
            mode = s.mode,
            activeMode = null,
            runningProfileId = null,
            runningProfileName = null,
            groups = emptyList(),
            outbounds = emptyList(),
            runtimeWarnings = emptyList(),
            startedAtMs = null,
            error = error,
            banner = banner,
            desiredEffective = s.desiredEffective,
            updates = s.updates,
            appliedEffective = null,
            recovery = recoveryCoordinator?.state?.value ?: s.recovery,
            pausedUntilMs = pausedUntilMs,
            pauseProfileName = pauseProfileName,
        )
    }

    // -------------------------------------------------------------- connected transitions

    private suspend fun handleSetMode(newMode: ProxyMode) {
        val current = _state.value
        if (newMode == (current.activeMode ?: current.mode)) return
        if (current.phase == ConnPhase.CONNECTING && newMode != ProxyMode.DIRECT) {
            // Switching between proxy modes must not silently cancel the user's pending connect.
            disconnect()
            val restartEpoch = sessionEpoch
            settingsStore.setMode(newMode.name.lowercase())
            if (sessionEpoch != restartEpoch) return
            _state.update { it.copy(mode = newMode) }
            requestConnect(Origin.UI)
            return
        }
        if (newMode == ProxyMode.DIRECT) {
            disconnect()
            settingsStore.setMode(AppSettings.MODE_DIRECT)
            _state.update { it.copy(mode = ProxyMode.DIRECT) }
            return
        }
        if (current.phase != ConnPhase.CONNECTED) {
            val oldMode = current.mode
            settingsStore.setMode(newMode.name.lowercase())
            _state.update { it.copy(mode = newMode, error = null) }
            if (oldMode == ProxyMode.DIRECT && settingsStore.current().autoReconnect) requestConnect(Origin.UI)
            return
        }
        if (transitionJob?.isActive == true) return
        transitionJob = scope.launch {
            cleanupJob?.join()
            gate.withLock {
                val session = active
                if (session == null || _state.value.phase != ConnPhase.CONNECTED || sessionEpoch != session.epoch) return@withLock
                val route = session.routing.withMode(newMode)
                val compiled = try {
                    route.compile(repository, session.profile.config, session.profile.manifest, session.effective, session.compiled.slot.alternate())
                } catch (t: Throwable) {
                    _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_002, t.message)) }
                    return@withLock
                }
                when (val ro = applyReload(session, compiled) {
                    if (!route.plan.hasScene) settingsStore.setMode(newMode.name.lowercase())
                }) {
                    is ReloadOutcome.Success -> {
                        active = session.copy(routing = route, compiled = compiled, warnings = compiled.warnings)
                        _state.update {
                            it.withRouting(route).copy(
                                mode = if (route.plan.hasScene) it.mode else newMode,
                                appliedPolicy = compiled.appliedPolicy,
                                policyDirty = false, nodeDirty = false,
                                runtimeWarnings = compiled.warnings,
                                error = null,
                                banner = null,
                                appPolicyAppliedGen = emptyMap(), rulesAppliedGen = null,
                            )
                        }
                        logStore.add(LogStore.LEVEL_INFO, "已切换模式：${newMode.label()}")
                        recoveryCoordinator?.notifySettingsChanged()
                    }
                    is ReloadOutcome.FailedRestored -> {
                        _state.update {
                            it.copy(
                                error = ErrorCatalog.describe(Codes.E_CORE_006, ro.reason),
                                banner = "切换模式失败，已恢复原模式",
                            )
                        }
                        logStore.add(LogStore.LEVEL_WARN, "切换模式失败，已恢复原模式：${Redactor.sanitize(ro.reason)}")
                    }
                    is ReloadOutcome.FailedUnrecoverable -> fullStopUnrecoverable(ro.newReason, ro.restoreReason)
                }
            }
        }
    }

    private suspend fun saveManualPick(pick: MemberPick, publish: suspend () -> Unit = {}) {
        val strategy = groupStrategyStore?.current()?.get(GroupStrategy.keyFor(pick.profileId, pick.groupId))
        pick.persist(settingsStore, strategy, { groupStrategyStore?.setStrategy(pick.profileId, pick.groupId, it) }, publish)
    }

    private suspend fun handleSelectProfile(id: String) {
        if (repository.index.value.currentId == id) return
        when (_state.value.phase) {
            ConnPhase.CONNECTING -> {
                _state.update { it.copy(banner = "正在连接中，请先断开后再切换配置") }
            }
            ConnPhase.DISCONNECTED -> executeSelectProfile(id)
            ConnPhase.CONNECTED -> {
                if (transitionJob?.isActive == true) return
                transitionJob = scope.launch {
                    cleanupJob?.join()
                    executeSelectProfile(id)
                }
            }
        }
    }

    private suspend fun executeSelectProfile(
        id: String,
        pick: MemberPick? = null,
    ): NodePickResult = when (_state.value.phase) {
        ConnPhase.CONNECTING -> {
            val msg = "正在连接中，请先断开后再切换配置"
            _state.update { it.copy(banner = msg) }
            NodePickResult.Failed(msg)
        }
        ConnPhase.DISCONNECTED -> gate.withLock {
            if (active != null || _state.value.phase != ConnPhase.DISCONNECTED) {
                return@withLock NodePickResult.Failed("连接状态已变化，请重试")
            }
            try {
                val from = repository.index.value.currentId
                val cand = repository.loadProfile(id)
                    ?: return@withLock NodePickResult.Failed("来源已删除或不可读，请重选").also { failure ->
                        _state.update { it.copy(banner = failure.reason) }
                    }
                pick?.invalidReason(cand.config, from)?.let { return@withLock NodePickResult.Failed(it) }
                if (pick != null) saveManualPick(pick) { repository.setCurrent(cand, from) }
                else repository.setCurrent(cand, from)
                logStore.add(LogStore.LEVEL_INFO, "已选择配置")
                NodePickResult.Success
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                _state.update { it.copy(banner = "未能切换配置，请重试") }
                NodePickResult.Failed("未能切换配置，请重试")
            }
        }
        ConnPhase.CONNECTED -> gate.withLock {
            val session = active
            if (session == null || _state.value.phase != ConnPhase.CONNECTED || sessionEpoch != session.epoch) {
                return@withLock NodePickResult.Failed("连接状态已变化，请重试")
            }
            val cand = repository.loadProfile(id)
            if (cand == null || repository.index.value.profiles.none { it.id == id }) {
                val msg = "来源已删除或不可读，请重选"
                _state.update { it.copy(banner = msg) }
                return@withLock NodePickResult.Failed(msg)
            }
            val from = session.profile.summary.id
            if (from != repository.index.value.currentId) return@withLock NodePickResult.Failed("当前配置已变更，请重选")
            pick?.invalidReason(cand.config, from)?.let { return@withLock NodePickResult.Failed(it) }
            val settings = settingsStore.current()
            val eff = SettingsResolver.effectiveSettings(cand.config, settings, ::isInstalled, app.packageName)
            if (eff.perAppMode == PerAppMode.ALLOW && eff.allowPackages.isEmpty()) {
                _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_APP_001)) }
                return@withLock NodePickResult.Failed("仅代理范围为空，未切换配置")
            }
            val selRes = SettingsResolver.cleanSelections(cand.config, settings.savedSelections[id].orEmpty())
            val base = resolveRouting(cand.config, settings, selRes.selections)
            val route = if (pick != null) base.select(pick.groupId, pick.memberId, manual = true) else base
            val compiled = try {
                route.compile(repository, cand.config, cand.manifest, eff, session.compiled.slot.alternate())
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_002, t.message)) }
                return@withLock NodePickResult.Failed("新配置编译失败，仍使用原配置")
            }
            when (val ro = applyReload(session, compiled) {
                if (pick != null && !route.plan.hasScene) saveManualPick(pick) { repository.setCurrent(cand, from) }
                else {
                    repository.setCurrent(cand, from)
                    if (selRes.changed) runCatching { settingsStore.replaceSelections(id, selRes.selections) }
                }
            }) {
                is ReloadOutcome.Success -> {
                    settleUsage()
                    usageTracker.endSession()
                    active = session.copy(
                        profile = cand,
                        effective = eff,
                        routing = route,
                        compiled = compiled,
                        warnings = compiled.warnings,
                    )
                    _state.update {
                        it.withRouting(route, eff).copy(
                            runningProfileId = id,
                            runningProfileName = cand.config.name,
                            runtimeWarnings = compiled.warnings,
                            appliedPolicy = compiled.appliedPolicy,
                            policyDirty = false, nodeDirty = false,
                            startedAtMs = System.currentTimeMillis(),
                            error = null,
                            banner = null,
                            appPolicyAppliedGen = emptyMap(), rulesAppliedGen = null,
                        )
                    }
                    logStore.add(LogStore.LEVEL_INFO, "已切换配置：${cand.config.name}")
                    NodePickResult.Success
                }
                is ReloadOutcome.FailedRestored -> {
                    _state.update {
                        it.copy(
                            error = ErrorCatalog.describe(Codes.E_CORE_006, ro.reason),
                            banner = "切换配置失败，仍使用原配置",
                        )
                    }
                    logStore.add(LogStore.LEVEL_WARN, "切换配置失败，仍使用原配置：${Redactor.sanitize(ro.reason)}")
                    NodePickResult.Failed("切换配置失败，仍使用原配置")
                }
                is ReloadOutcome.FailedUnrecoverable -> {
                    fullStopUnrecoverable(ro.newReason, ro.restoreReason)
                    NodePickResult.Failed("切换失败，连接已断开")
                }
            }
        }
    }

    private suspend fun selectAndSaveMember(pick: MemberPick): NodePickResult {
        val (profileId, groupId, memberId) = pick
        val freshConfig = repository.loadProfile(profileId)?.config
            ?: return NodePickResult.Failed("来源已删除或不可读，请重选")
        val currentId = repository.index.value.currentId
        pick.invalidReason(freshConfig, currentId)?.let { return NodePickResult.Failed(it) }
        val group = freshConfig.groups.first { it.id == groupId }
        val atStart = active
        if (atStart != null && _state.value.phase == ConnPhase.CONNECTED) {
            // Pending edits can differ from the active kernel even if node and group ids still match.
            if (!isEpochCurrent(atStart.epoch) || pick.invalidReason(atStart.compiled.appliedConfig, currentId) != null) {
                return NodePickResult.Failed("运行配置已变化，请先应用更改")
            }
            val previous = _state.value.groups.firstOrNull { it.tag == groupId }?.selected?.takeIf { it.isNotBlank() }
                ?: (atStart.selections[groupId] ?: group.members.first()).let { if (it == Targets.DIRECT) Reserved.DIRECT_OUTBOUND else it }
            val kernelTag = if (memberId == Targets.DIRECT) Reserved.DIRECT_OUTBOUND else memberId
            try {
                bridge.selectOutbound(groupId, kernelTag)
            } catch (t: Throwable) {
                logStore.add(LogStore.LEVEL_WARN, "切换节点失败：${Redactor.sanitize(t.message ?: "未知错误")}")
                _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_006, t.message)) }
                return NodePickResult.Failed("内核拒绝了该选择")
            }
            val confirmed = withTimeoutOrNull(3_000L) {
                _state.first { s -> s.phase != ConnPhase.CONNECTED || s.groups.any { it.tag == groupId && it.selected == kernelTag } }
            } != null
            if (active !== atStart || _state.value.phase != ConnPhase.CONNECTED) {
                return NodePickResult.Failed("连接已变化，未保存选择")
            }
            try {
                check(confirmed) { "内核未确认选择" }
                if (!atStart.routing.plan.hasScene) saveManualPick(pick) {
                    check(active === atStart && isEpochCurrent(atStart.epoch))
                }
            } catch (failure: Exception) {
                if (active === atStart && isEpochCurrent(atStart.epoch) && previous != kernelTag) {
                    runCatching { bridge.selectOutbound(groupId, previous) }.onFailure {
                        logStore.add(LogStore.LEVEL_WARN, "未能恢复原选择")
                        return NodePickResult.Failed("恢复选择失败，请重新连接")
                    }
                }
                if (!confirmed) return NodePickResult.Failed("内核未确认该选择")
                throw failure
            }
            active?.takeIf { it === atStart }?.let { session ->
                val route = session.routing.select(groupId, memberId, manual = true)
                active = session.copy(routing = route)
                _state.update { it.withRouting(route) }
            }
            val memberName = resolveMemberName(freshConfig, memberId)
            logStore.add(LogStore.LEVEL_INFO, "已手选：${group.name} → $memberName")
        } else {
            if (atStart != null || _state.value.phase != ConnPhase.DISCONNECTED) {
                return NodePickResult.Failed("连接状态已变化，请重试")
            }
            saveManualPick(pick)
            val memberName = resolveMemberName(freshConfig, memberId)
            logStore.add(LogStore.LEVEL_INFO, "已保存手选：${group.name} → $memberName（连接后生效）")
        }
        // Explicit manual choice overrides an automatic group strategy back to manual (PRD §3.6 B).
        groupSelectionCoordinator?.notifyStrategyChanged()
        return NodePickResult.Success
    }

    private suspend fun applyReload(
        session: ActiveSession,
        candidate: CompiledRuntime,
        preserveSessionMemory: Boolean = false,
        commit: suspend () -> Unit = {},
    ): ReloadOutcome = withContext(NonCancellable) {
        fun current() = isEpochCurrent(session.epoch)
        suspend fun activate(runtime: CompiledRuntime) {
            ensureEpoch(session.epoch)
            bridge.stopClient(preserveTrafficWatch = true)
            recordUsage(latestStatus, latestStatusAtMs ?: System.currentTimeMillis())
            speedTester.beginSession()
            if (preserveSessionMemory) {
                connections.demoteActiveForSoftReload()
            } else {
                connections.clear()
                // Network recovery and rollback also reset the store's generation to zero.
                _state.update { it.copy(appPolicyAppliedGen = emptyMap(), rulesAppliedGen = null) }
            }
            clearTraffic(reloading = true)
            _state.update { it.copy(groups = emptyList(), outbounds = emptyList()) }
            bridge.startOrReloadService(runtime.configJson)
            ensureEpoch(session.epoch)
            // The connection event stream belongs to the old service and must be resubscribed.
            bridge.startClient()
        }
        reloadTransaction(
            current = ::current,
            verify = {
                check(candidate.slot != session.compiled.slot)
                repository.writeRuntimeFiles(candidate)
                bridge.checkConfig(candidate.configJson)
            },
            activate = { activate(candidate) },
            commit = commit,
            restore = { restart ->
                // Candidate verification never touches the active slot. The previous slot still
                // has its exact rules and the kernel's most recent confirmed manual selection.
                if (restart) {
                    activate(session.compiled)
                    if (preserveSessionMemory) {
                        // Requests during the rejected candidate cannot prove the restored policy.
                        _state.update { it.copy(appPolicyAppliedGen = emptyMap(), rulesAppliedGen = connections.generation) }
                    }
                }
            },
        )
    }

    private suspend fun fullStopUnrecoverable(newReason: String, restoreReason: String) {
        recoveryCoordinator?.onSessionCancelled()
        val session = active
        sessionEpoch++
        active = null
        transitionJob = null
        session?.timeoutJob?.cancel()
        speedTester.endSession()
        connections.clear()
        runCatching { bridge.stopClient() }
        runCatching { bridge.closeService() }
        runCatching { bridge.closeServer() }
        val svc = session?.service ?: liveService
        if (svc != null) {
            withContext(Dispatchers.Main.immediate) {
                svc.closeTun()
                svc.shutdownService()
            }
        }
        resetToDisconnected(
            error = ErrorCatalog.describe(
                Codes.E_APP_004,
                "新配置失败：${Redactor.sanitize(newReason)}；旧配置恢复失败：${Redactor.sanitize(restoreReason)}",
            ),
        )
        logStore.add(
            LogStore.LEVEL_ERROR,
            "新配置启动失败且旧配置恢复失败，已断开：${Redactor.sanitize(newReason)} / ${Redactor.sanitize(restoreReason)}",
        )
    }

    // ------------------------------------------------------------------ coroutine callbacks

    override fun onStatus(status: CoreStatus) {
        if (active == null) return
        latestStatus = status
        latestStatusAtMs = System.currentTimeMillis()
    }

    override fun onGroups(groups: List<CoreGroup>) {
        if (active == null) return
        _state.update { it.copy(groups = groups) }
    }

    override fun onOutbounds(items: List<CoreGroupItem>) {
        if (active == null) return
        _state.update { it.copy(outbounds = items) }
    }

    override fun onConnections(connections: List<CoreConnection>) {
        if (active == null) return
        this.connections.update(connections)
        recoveryCoordinator?.onConnections(connections)
        if (appUsageStore != null && connections.isNotEmpty()) {
            val samples = connections.mapNotNull { c ->
                if (c.upload <= 0L && c.download <= 0L) return@mapNotNull null
                val singlePkg = if (c.packageNames.size == 1) c.packageNames.first() else null
                com.wisp.app.data.AppFlowSample(
                    key = "${c.id}@${c.createdAtMs}",
                    packageName = singlePkg,
                    isDirect = com.wisp.app.data.AppUsageTracker.isDirectOutbound(c.outbound),
                    isReject = com.wisp.app.data.AppUsageTracker.isRejectOutbound(c.outbound),
                    upload = c.upload,
                    download = c.download,
                    closed = c.closedAtMs > 0L,
                )
            }
            onAppFlowSamples(samples)
        }
    }

    override fun onAppFlowSamples(samples: List<com.wisp.app.data.AppFlowSample>) {
        if (active == null || appUsageStore == null || samples.isEmpty()) return
        synchronized(appUsageTracker) {
            val deltas = appUsageTracker.observe(samples)
            if (deltas.isNotEmpty()) appUsageStore.recordBatch(deltas, System.currentTimeMillis())
        }
    }

    override fun onProxyTrafficConfirmed(nodeId: String) {
        if (active == null) return
        recoveryCoordinator?.onProxyTrafficConfirmed(nodeId)
    }

    override fun onLogs(lines: List<CoreLogLine>) {
        logStore.addCore(lines)
    }

    override fun onLogsCleared() {
        logStore.clear()
    }

    override fun onClientConnected() {
        logStore.add(LogStore.LEVEL_INFO, "内核状态通道已连接")
    }

    override fun onClientDisconnected(message: String) {
        if (active == null) return
        logStore.add(LogStore.LEVEL_WARN, "内核状态通道断开：${Redactor.sanitize(message)}")
    }

    // --------------------------------------------------------------------- helpers / UI text

    private fun summaryFor(prepared: PreparedProfile): ProfileSummary = ProfileSummary(
        id = prepared.profileId,
        name = prepared.config.name,
        updatedAt = prepared.config.updatedAt,
        sourceKind = prepared.config.source.kind,
        sourceUrl = prepared.config.source.url,
        sourceHost = prepared.config.source.url?.let { com.wisp.app.data.hostOfUrl(it) },
        nodes = prepared.config.nodes.size,
        groups = prepared.config.groups.size,
        rules = prepared.config.rules.size,
        ruleSets = prepared.config.ruleSets.size,
        revision = prepared.revision,
        warningCount = prepared.warnings.count { it.severity == Diagnostic.SEV_WARNING },
    )

    private fun resolveMemberName(config: com.wisp.core.model.WispConfig, id: String): String = when (id) {
        Targets.DIRECT -> "直连"
        Targets.REJECT -> "拒绝"
        else -> config.groups.firstOrNull { it.id == id }?.name
            ?: config.nodes.firstOrNull { it.id == id }?.name
            ?: id
    }

    private fun resolveActualNode(s: RunState): String? {
        val config = repository.currentConfig.value ?: active?.profile?.config ?: return null
        val defaultGroup = config.groups.firstOrNull { it.id == config.defaultProxy } ?: return null
        return followNode(config, s.groups, defaultGroup.id, 0)
    }

    private fun followNode(
        config: com.wisp.core.model.WispConfig,
        groups: List<CoreGroup>,
        tag: String,
        depth: Int,
    ): String? {
        if (depth > 8) return null
        val group = config.groups.firstOrNull { it.id == tag }
        if (group == null) {
            return config.nodes.firstOrNull { it.id == tag }?.name ?: when (tag) {
                Reserved.DIRECT_OUTBOUND, Targets.DIRECT -> "直连"
                Targets.REJECT -> "拒绝"
                else -> null
            }
        }
        val kernelGroup = groups.firstOrNull { it.tag == tag }
        val chosen = kernelGroup?.selected?.takeIf { it.isNotBlank() }
            ?: return null
        if (chosen == Reserved.DIRECT_OUTBOUND || chosen == Targets.DIRECT) return "直连"
        return followNode(config, groups, chosen, depth + 1)
    }

    companion object {
        private const val USAGE_FLUSH_TICKS = 15
    }

    private data class NotificationContent(
        val phase: ConnPhase,
        val mode: ProxyMode,
        val profileName: String?,
        val nodeName: String?,
        val health: ConnectionHealth,
    )

    private fun updateNotification(content: NotificationContent) {
        val svc = active?.service ?: return
        val modeLabel = content.mode.label()
        val profile = content.profileName ?: "未选择配置"
        val title = when {
            content.phase == ConnPhase.CONNECTING -> "正在连接… · ${modeLabel}模式"
            content.health == ConnectionHealth.WAITING_NETWORK -> "无网络 · ${modeLabel}模式"
            content.health == ConnectionHealth.RECOVERING -> "正在恢复连接…"
            content.health == ConnectionHealth.CHECKING -> "正在确认连接…"
            content.health == ConnectionHealth.UNCONFIRMED -> "连接待确认 · ${modeLabel}模式"
            content.health == ConnectionHealth.RECOVERY_FAILED -> "恢复未完成 · ${modeLabel}模式"
            else -> "已连接 · ${modeLabel}模式"
        }
        val text = buildString {
            append(profile)
            if (content.nodeName != null) append(" · ").append(content.nodeName)
        }
        runCatching {
            svc.updateNotification(
                notifications.build(
                    title = title,
                    text = text,
                    mode = content.mode,
                    connected = content.phase == ConnPhase.CONNECTED,
                ),
            )
        }
    }
}
