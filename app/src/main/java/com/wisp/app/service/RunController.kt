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
import com.wisp.app.data.CompiledRuntime
import com.wisp.app.data.ConnectionStore
import com.wisp.app.data.CurrentProfile
import com.wisp.app.data.LogStore
import com.wisp.app.data.PrepareOutcome
import com.wisp.app.data.PreparedProfile
import com.wisp.app.data.ProfileRepository
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.Redactor
import com.wisp.app.data.SettingsResolver
import com.wisp.app.data.SettingsStore
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.data.SpeedTester
import com.wisp.app.data.TrafficSampler
import com.wisp.app.data.TrafficSnapshot
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.GroupType
import com.wisp.core.model.ImportReport
import com.wisp.core.model.Reserved
import com.wisp.core.model.Targets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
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
) : CoreEventListener {
    private val _state = MutableStateFlow(RunState())
    val state: StateFlow<RunState> = _state.asStateFlow()

    private val _permissionRequests = MutableSharedFlow<Intent>(extraBufferCapacity = 2)
    val permissionRequests: SharedFlow<Intent> = _permissionRequests

    private val trafficSampler = TrafficSampler()
    private val _traffic = MutableStateFlow(TrafficSnapshot())
    val traffic: StateFlow<TrafficSnapshot> = _traffic.asStateFlow()

    private val gate = Mutex()
    private var transitionJob: Job? = null
    private var cleanupJob: Job? = null
    @Volatile private var active: ActiveSession? = null
    private var pendingConnect: PendingConnect? = null
    @Volatile private var sessionEpoch = 0L
    private var serviceAwait: ServiceAwait? = null

    @Volatile
    private var liveService: WispVpnService? = null

    private data class PendingConnect(val origin: Origin)
    private data class ServiceAwait(val epoch: Long, val deferred: CompletableDeferred<WispVpnService>)
    private class StaleSessionException : CancellationException("会话已过期")

    private data class ActiveSession(
        val epoch: Long,
        val mode: ProxyMode,
        val profile: CurrentProfile,
        val effective: EffectiveSettings,
        val selections: Map<String, String>,
        val compiled: CompiledRuntime,
        val warnings: List<Diagnostic>,
        @Volatile var service: WispVpnService? = null,
        var timeoutJob: Job? = null,
    )

    // Prevent another import/delete from collecting files belonging to a prepared candidate.
    private val profileWrites = Mutex()

    init {
        bridge.listener = this
    }

    fun start() {
        scope.launch {
            combine(settingsStore.flow, repository.currentConfig) { settings, config -> settings to config }
                .collect { (settings, config) ->
                    val mode = modeOf(settings.mode)
                    val desired = config?.let {
                        SettingsResolver.effectiveSettings(it, settings, ::isInstalled, app.packageName)
                    }
                    _state.update { it.copy(mode = mode, desiredEffective = desired) }
                }
        }
        scope.launch {
            _state.collect { s -> updateNotification(s) }
        }
        // One sample per second for the current session only; cleared on connect/disconnect/reload.
        scope.launch {
            while (true) {
                delay(1_000L)
                val s = _state.value
                if (s.phase == ConnPhase.CONNECTED) {
                    _traffic.value = trafficSampler.tick(System.currentTimeMillis(), s.status, s.statusAtMs)
                }
            }
        }
    }

    private fun clearTraffic() {
        trafficSampler.reset()
        _traffic.value = TrafficSnapshot()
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
        when (_state.value.phase) {
            ConnPhase.CONNECTED, ConnPhase.CONNECTING -> disconnect()
            ConnPhase.DISCONNECTED -> requestConnect(origin)
        }
    }

    fun requestConnect(origin: Origin = Origin.UI) {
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

    private fun scheduleCleanup(service: WispVpnService?, session: ActiveSession?) {
        val job = scope.launch {
            withContext(NonCancellable) {
                gate.withLock {
                    runCatching { bridge.stopClient() }
                    runCatching { bridge.closeService() }
                    runCatching { bridge.closeServer() }
                    val svc = service ?: liveService
                    if (svc != null) {
                        svc.closeTun()
                        svc.shutdownService()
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

    fun selectGroupMember(groupId: String, memberId: String) {
        scope.launch { gate.withLock { handleSelectGroupMember(groupId, memberId) } }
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

    fun reapplySettings() {
        if (_state.value.phase != ConnPhase.CONNECTED) return
        if (transitionJob?.isActive == true) return
        transitionJob = scope.launch {
            cleanupJob?.join()
            gate.withLock {
                val session = active
                if (session == null || _state.value.phase != ConnPhase.CONNECTED || sessionEpoch != session.epoch) return@withLock
                val settings = settingsStore.current()
                val eff = SettingsResolver.effectiveSettings(session.profile.config, settings, ::isInstalled, app.packageName)
                if (eff.perAppMode == PerAppMode.ALLOW && eff.allowPackages.isEmpty()) {
                    _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_APP_001)) }
                    logStore.add(LogStore.LEVEL_WARN, "未能应用设置：仅代理模式没有有效应用")
                    return@withLock
                }
                val compiled = try {
                    repository.compileRuntime(session.profile.config, session.profile.manifest, session.mode, eff, session.selections, session.compiled.slot.alternate())
                } catch (t: Throwable) {
                    _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_002, t.message)) }
                    return@withLock
                }
                when (val outcome = applyReload(session, compiled)) {
                    is ReloadOutcome.Success -> {
                        active = session.copy(effective = eff, compiled = compiled, warnings = compiled.warnings)
                        _state.update {
                            it.copy(
                                appliedEffective = eff,
                                runtimeWarnings = compiled.warnings,
                                startedAtMs = System.currentTimeMillis(),
                                error = null,
                                banner = "设置已应用并重新加载内核",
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
            }
        }
    }

    suspend fun updateProfile(id: String, replacementText: String?): ImportReport =
        changeProfile { repository.prepareUpdate(id, replacementText) }

    /**
     * Manual subscription refresh from the UI (PRD §3.3 C). Keeps in-place progress and the
     * failure reason in [RunState.update]; a failure never changes the last success time and
     * identical content never restarts the running session.
     */
    suspend fun updateProfileFromUi(id: String) {
        val previous = _state.value.update
        if (previous?.profileId == id && previous.busy) return
        _state.update { it.copy(update = UpdateUi(profileId = id, busy = true)) }
        logStore.add(LogStore.LEVEL_INFO, "开始更新订阅")
        try {
            withContext(Dispatchers.Main.immediate) {
                profileWrites.withLock {
                    val outcome = try {
                        repository.prepareUpdate(id, null)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        logStore.add(LogStore.LEVEL_ERROR, "订阅更新失败：${Redactor.sanitize(t.message ?: t.javaClass.simpleName)}")
                        PrepareOutcome.Failed(listOf(Diagnostic(Codes.E_SUB_005, "subscription", "订阅更新失败", Diagnostic.SEV_ERROR)))
                    }
                    when (outcome) {
                        is PrepareOutcome.Failed -> {
                            val first = outcome.errors.firstOrNull()
                            val err = ErrorCatalog.describe(first?.code ?: Codes.E_SUB_005, first?.message)
                            _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = false, error = err)) }
                            logStore.add(LogStore.LEVEL_WARN, "订阅更新失败：${err.title}")
                        }
                        is PrepareOutcome.Unchanged -> {
                            repository.markUnchanged(id, outcome.fetchedAt, outcome.userinfo, outcome.refreshUserinfo)
                            val issues = ImportOutcomeMapper.map(ImportReport(true, profileId = id, warnings = outcome.warnings)).resourceIssues
                            _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = true, unchanged = true, issues = issues)) }
                            logStore.add(LogStore.LEVEL_INFO, "订阅内容无变化，已刷新状态")
                        }
                        is PrepareOutcome.UnchangedResources -> {
                            val issues = ImportOutcomeMapper.map(ImportReport(true, profileId = id, warnings = outcome.warnings)).resourceIssues
                            _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = true, unchanged = true, issues = issues)) }
                            logStore.add(LogStore.LEVEL_WARN, "资源重试失败，继续沿用原缓存")
                        }
                        is PrepareOutcome.Ready -> {
                            val candidate = outcome.prepared
                            val report = try {
                                gate.withLock { withContext(NonCancellable) { commitProfile(candidate) } }
                            } finally {
                                withContext(NonCancellable) { repository.discardIfUncommitted(candidate) }
                            }
                            if (report.ok) {
                                val issues = ImportOutcomeMapper.map(report).resourceIssues
                                _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = true, issues = issues)) }
                                logStore.add(LogStore.LEVEL_INFO, "订阅已更新：${candidate.config.name}")
                            } else {
                                val first = report.errors.firstOrNull()
                                val err = ErrorCatalog.describe(first?.code ?: Codes.E_SUB_005, first?.message)
                                _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = false, error = err)) }
                                logStore.add(LogStore.LEVEL_WARN, "订阅更新未生效：${err.title}")
                            }
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = false, error = ErrorCatalog.describe(Codes.E_SUB_005, "更新已取消"))) }
            throw ce
        } catch (t: Throwable) {
            logStore.add(LogStore.LEVEL_ERROR, "订阅更新失败：${Redactor.sanitize(t.message ?: t.javaClass.simpleName)}")
            val err = ErrorCatalog.describe(Codes.E_APP_003, t.message)
            _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = false, error = err)) }
        }
    }

    /**
     * Retries only the missing/failed resources of an existing profile without re-downloading or
     * re-parsing its content (PRD §3.3 C). Failures keep the stored revision and cache untouched.
     */
    suspend fun retryResourcesFromUi(id: String) {
        val previous = _state.value.update
        if (previous?.profileId == id && previous.busy) return
        _state.update { it.copy(update = UpdateUi(profileId = id, busy = true)) }
        logStore.add(LogStore.LEVEL_INFO, "开始重试下载资源")
        try {
            withContext(Dispatchers.Main.immediate) {
                profileWrites.withLock {
                    val outcome = try {
                        repository.retryResources(id)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        PrepareOutcome.Failed(listOf(Diagnostic(Codes.W_IMPORT_RESOURCE_SKIPPED, "resources", "资源重试失败", Diagnostic.SEV_ERROR)))
                    }
                    when (outcome) {
                        is PrepareOutcome.Failed -> {
                            val first = outcome.errors.firstOrNull()
                            val err = ErrorCatalog.describe(first?.code ?: Codes.W_IMPORT_RESOURCE_SKIPPED, first?.message)
                            val issues = ImportOutcomeMapper.map(ImportReport(true, profileId = id, warnings = outcome.warnings)).resourceIssues
                            _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = false, error = err, issues = issues)) }
                            logStore.add(LogStore.LEVEL_WARN, "资源重试失败：${err.title}")
                        }
                        is PrepareOutcome.UnchangedResources -> {
                            val issues = ImportOutcomeMapper.map(ImportReport(true, profileId = id, warnings = outcome.warnings)).resourceIssues
                            _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = true, unchanged = true, issues = issues)) }
                            logStore.add(LogStore.LEVEL_WARN, "资源重试失败，继续沿用原缓存")
                        }
                        is PrepareOutcome.Ready -> {
                            val candidate = outcome.prepared
                            val report = try {
                                gate.withLock { withContext(NonCancellable) { commitProfile(candidate) } }
                            } finally {
                                withContext(NonCancellable) { repository.discardIfUncommitted(candidate) }
                            }
                            if (report.ok) {
                                val issues = ImportOutcomeMapper.map(report).resourceIssues
                                _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = true, issues = issues)) }
                                logStore.add(LogStore.LEVEL_INFO, "资源已重试下载")
                            } else {
                                val first = report.errors.firstOrNull()
                                val err = ErrorCatalog.describe(first?.code ?: Codes.E_APP_003, first?.message)
                                _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = false, error = err)) }
                                logStore.add(LogStore.LEVEL_WARN, "资源重试未生效：${err.title}")
                            }
                        }
                        is PrepareOutcome.Unchanged -> Unit
                    }
                }
            }
        } catch (ce: CancellationException) {
            _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = false, error = ErrorCatalog.describe(Codes.E_APP_003, "重试已取消"))) }
            throw ce
        } catch (t: Throwable) {
            logStore.add(LogStore.LEVEL_ERROR, "资源重试失败：${Redactor.sanitize(t.message ?: t.javaClass.simpleName)}")
            _state.update { it.copy(update = UpdateUi(profileId = id, busy = false, ok = false, error = ErrorCatalog.describe(Codes.E_APP_003, t.message))) }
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
                        is PrepareOutcome.UnchangedResources ->
                            ImportReport(false, profileId = null, warnings = outcome.warnings, errors = listOf(
                                Diagnostic(Codes.W_IMPORT_RESOURCE_SKIPPED, "resources", "资源仍不可用，已保留原配置", Diagnostic.SEV_WARNING),
                            ))
                        is PrepareOutcome.Unchanged -> {
                            repository.markUnchanged(
                                outcome.profileId, outcome.fetchedAt, outcome.userinfo, outcome.refreshUserinfo,
                            )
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

    private suspend fun commitProfile(prepared: PreparedProfile): ImportReport {
        val id = prepared.profileId
        // Group choices can change while a subscription downloads. Read them under the commit gate.
        val settings = settingsStore.current()
        val sel = SettingsResolver.cleanSelections(prepared.config, settings.savedSelections[id].orEmpty())
        val report = repository.reportFor(prepared).copy(warnings = prepared.warnings + sel.warnings.map {
            Diagnostic(Codes.W_IMPORT_SELECTION_INVALID, "groups", it)
        })
        val session = active
        if (session == null || session.profile.summary.id != id) {
            repository.promote(prepared, sel)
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
        val compiled = try {
            repository.compileRuntime(prepared.config, prepared.manifest, session.mode, eff, sel.selections, session.compiled.slot.alternate())
        } catch (e: Exception) {
            return failure(Codes.E_CORE_002, "配置编译失败，已保留旧版本")
        }
        val result = try {
            applyReload(session, compiled) {
                repository.promote(prepared, sel)
            }
        } catch (_: CancellationException) {
            return if (repository.isCommitted(prepared)) report else failure(Codes.E_CORE_006, "连接已结束，未更新配置")
        }
        return when (result) {
            ReloadOutcome.Success -> {
                active = session.copy(
                    profile = CurrentProfile(summaryFor(prepared), prepared.config, prepared.manifest),
                    effective = eff, selections = sel.selections, compiled = compiled, warnings = compiled.warnings,
                )
                _state.update { it.copy(
                    runningProfileName = prepared.config.name, runtimeWarnings = compiled.warnings,
                    appliedEffective = eff, startedAtMs = System.currentTimeMillis(), error = null,
                    banner = "配置已更新并生效",
                ) }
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
            val next = repository.deleteProfile(id)
            _state.update { it.copy(banner = "配置已删除") }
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

        val profile = repository.loadCurrent()
        if (profile == null) {
            _state.update {
                it.copy(error = UiError(Codes.E_APP_003, "还没有可用配置", "请先在“配置”页导入订阅、分享链接或文件。"))
            }
            return
        }
        val selRes = SettingsResolver.cleanSelections(profile.config, settings.savedSelections[profile.summary.id].orEmpty())
        if (selRes.changed) {
            settingsStore.replaceSelections(profile.summary.id, selRes.selections)
            selRes.warnings.forEach { logStore.add(LogStore.LEVEL_WARN, it) }
        }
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
        val compiled = try {
            repository.compileRuntime(profile.config, profile.manifest, effectiveMode, eff, selRes.selections)
        } catch (t: Throwable) {
            failConnectMessage(ErrorCatalog.describe(Codes.E_CORE_002, t.message), t)
            return
        }
        startSession(profile, effectiveMode, eff, selRes.selections, compiled, comingFromDirect)
    }

    private fun _emitPermission(intent: Intent) {
        val emitted = _permissionRequests.tryEmit(intent)
        if (!emitted) {
            scope.launch { _permissionRequests.emit(intent) }
        }
    }

    private suspend fun startSession(
        profile: CurrentProfile,
        mode: ProxyMode,
        eff: EffectiveSettings,
        selections: Map<String, String>,
        compiled: CompiledRuntime,
        comingFromDirect: Boolean,
    ) {
        val epoch = ++sessionEpoch
        val session = ActiveSession(
            epoch = epoch,
            mode = mode,
            profile = profile,
            effective = eff,
            selections = selections,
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
                runningProfileId = profile.summary.id,
                runningProfileName = profile.config.name,
                status = null,
                statusAtMs = null,
                groups = emptyList(),
                outbounds = emptyList(),
                runtimeWarnings = compiled.warnings,
                startedAtMs = null,
                error = null,
                banner = null,
                appliedEffective = eff,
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
            if (comingFromDirect) {
                settingsStore.setMode(mode.name.lowercase())
            }
            runCatching { settingsStore.setStartNotice(null) }
            ensureEpoch(epoch)
            _state.update {
                it.copy(
                    phase = ConnPhase.CONNECTED,
                    mode = mode,
                    activeMode = mode,
                    startedAtMs = System.currentTimeMillis(),
                    error = null,
                    appliedEffective = eff,
                )
            }
            logStore.add(LogStore.LEVEL_INFO, "已连接：${profile.config.name}（${mode.label()}模式）")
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
        session.timeoutJob?.cancel()
        if (serviceAwait?.epoch == session.epoch) serviceAwait = null
        if (active === session) active = null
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
        if (t != null) logStore.add(LogStore.LEVEL_ERROR, "连接失败：${Redactor.sanitize(t.message ?: t.javaClass.simpleName)}")
        active = null
        _state.update {
            it.copy(
                phase = ConnPhase.DISCONNECTED,
                activeMode = null,
                runningProfileId = null,
                runningProfileName = null,
                status = null,
                groups = emptyList(),
                outbounds = emptyList(),
                startedAtMs = null,
                appliedEffective = null,
                error = error,
            )
        }
    }

    private fun resetToDisconnected(error: UiError? = null, banner: String? = null) {
        val s = _state.value
        clearTraffic()
        _state.value = RunState(
            phase = ConnPhase.DISCONNECTED,
            mode = s.mode,
            activeMode = null,
            runningProfileId = null,
            runningProfileName = null,
            status = null,
            statusAtMs = null,
            groups = emptyList(),
            outbounds = emptyList(),
            runtimeWarnings = emptyList(),
            startedAtMs = null,
            error = error,
            banner = banner,
            desiredEffective = s.desiredEffective,
            appliedEffective = null,
        )
    }

    // -------------------------------------------------------------- connected transitions

    private suspend fun handleSetMode(newMode: ProxyMode) {
        val current = _state.value
        if (newMode == current.mode && current.phase != ConnPhase.CONNECTING) return
        if (current.phase == ConnPhase.CONNECTING) {
            val oldMode = current.mode
            disconnect()
            if (newMode == ProxyMode.DIRECT) {
                settingsStore.setMode(AppSettings.MODE_DIRECT)
                _state.update { it.copy(mode = ProxyMode.DIRECT) }
            } else {
                settingsStore.setMode(newMode.name.lowercase())
                _state.update { it.copy(mode = newMode) }
                if (oldMode == ProxyMode.DIRECT && settingsStore.current().autoReconnect) requestConnect(Origin.UI)
            }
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
                val compiled = try {
                    repository.compileRuntime(session.profile.config, session.profile.manifest, newMode, session.effective, session.selections, session.compiled.slot.alternate())
                } catch (t: Throwable) {
                    _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_002, t.message)) }
                    return@withLock
                }
                when (val ro = applyReload(session, compiled) { settingsStore.setMode(newMode.name.lowercase()) }) {
                    is ReloadOutcome.Success -> {
                        active = session.copy(mode = newMode, compiled = compiled, warnings = compiled.warnings)
                        _state.update {
                            it.copy(
                                mode = newMode,
                                activeMode = newMode,
                                startedAtMs = System.currentTimeMillis(),
                                runtimeWarnings = compiled.warnings,
                                error = null,
                                banner = "已切换到${newMode.label()}模式",
                            )
                        }
                        logStore.add(LogStore.LEVEL_INFO, "已切换模式：${newMode.label()}")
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

    private suspend fun handleSelectProfile(id: String) {
        if (repository.index.value.currentId == id) return
        when (_state.value.phase) {
            ConnPhase.CONNECTING -> {
                _state.update { it.copy(banner = "正在连接中，请先断开后再切换配置") }
            }
            ConnPhase.DISCONNECTED -> {
                gate.withLock {
                    if (active == null) repository.setCurrent(id)
                }
                logStore.add(LogStore.LEVEL_INFO, "已选择配置")
            }
            ConnPhase.CONNECTED -> {
                if (transitionJob?.isActive == true) return
                transitionJob = scope.launch {
                    cleanupJob?.join()
                    gate.withLock {
                        val session = active
                        if (session == null || _state.value.phase != ConnPhase.CONNECTED || sessionEpoch != session.epoch) return@withLock
                        val cand = repository.loadProfile(id)
                        if (cand == null) {
                            _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_002, "配置内容不可读")) }
                            return@withLock
                        }
                        val settings = settingsStore.current()
                        val eff = SettingsResolver.effectiveSettings(cand.config, settings, ::isInstalled, app.packageName)
                        if (eff.perAppMode == PerAppMode.ALLOW && eff.allowPackages.isEmpty()) {
                            _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_APP_001)) }
                            return@withLock
                        }
                        val selRes = SettingsResolver.cleanSelections(cand.config, settings.savedSelections[id].orEmpty())
                        if (selRes.changed) settingsStore.replaceSelections(id, selRes.selections)
                        val compiled = try {
                            repository.compileRuntime(cand.config, cand.manifest, session.mode, eff, selRes.selections, session.compiled.slot.alternate())
                        } catch (t: Throwable) {
                            _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_002, t.message)) }
                            return@withLock
                        }
                        when (val ro = applyReload(session, compiled) { repository.setCurrent(id) }) {
                            is ReloadOutcome.Success -> {
                                active = session.copy(
                                    profile = cand,
                                    effective = eff,
                                    selections = selRes.selections,
                                    compiled = compiled,
                                    warnings = compiled.warnings,
                                )
                                _state.update {
                                    it.copy(
                                        runningProfileId = id,
                                        runningProfileName = cand.config.name,
                                        runtimeWarnings = compiled.warnings,
                                        appliedEffective = eff,
                                        startedAtMs = System.currentTimeMillis(),
                                        error = null,
                                        banner = "已切换到配置「${cand.config.name}」",
                                    )
                                }
                                logStore.add(LogStore.LEVEL_INFO, "已切换配置：${cand.config.name}")
                            }
                            is ReloadOutcome.FailedRestored -> {
                                _state.update {
                                    it.copy(
                                        error = ErrorCatalog.describe(Codes.E_CORE_006, ro.reason),
                                        banner = "切换配置失败，仍使用原配置",
                                    )
                                }
                                logStore.add(LogStore.LEVEL_WARN, "切换配置失败，仍使用原配置：${Redactor.sanitize(ro.reason)}")
                            }
                            is ReloadOutcome.FailedUnrecoverable -> fullStopUnrecoverable(ro.newReason, ro.restoreReason)
                        }
                    }
                }
            }
        }
    }

    private suspend fun handleSelectGroupMember(groupId: String, memberId: String) {
        val profile = active?.profile ?: repository.loadCurrent() ?: return
        val group = profile.config.groups.firstOrNull { it.id == groupId } ?: return
        if (group.type != GroupType.SELECT || memberId !in group.members) return
        val profileId = profile.summary.id
        val atStart = active
        val connected = _state.value.phase == ConnPhase.CONNECTED && atStart != null
        if (connected) {
            val kernelTag = if (memberId == Targets.DIRECT) Reserved.DIRECT_OUTBOUND else memberId
            try {
                bridge.selectOutbound(groupId, kernelTag)
            } catch (t: Throwable) {
                logStore.add(LogStore.LEVEL_WARN, "切换节点失败：${Redactor.sanitize(t.message ?: "未知错误")}")
                _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_006, t.message)) }
                return
            }
            val confirmed = withTimeoutOrNull(3_000L) {
                _state.first { s -> s.groups.any { it.tag == groupId && it.selected == kernelTag } }
            } != null
            if (active !== atStart) return
            if (!confirmed) {
                logStore.add(LogStore.LEVEL_WARN, "内核未确认手选，未保存该选择")
                _state.update { it.copy(error = ErrorCatalog.describe(Codes.E_CORE_006, "内核未确认选择")) }
                return
            }
            settingsStore.saveSelection(profileId, groupId, memberId)
            active?.takeIf { it === atStart }?.let { session ->
                active = session.copy(selections = session.selections + (groupId to memberId))
            }
            val memberName = resolveMemberName(profile.config, memberId)
            logStore.add(LogStore.LEVEL_INFO, "已手选：${group.name} → $memberName")
        } else {
            settingsStore.saveSelection(profileId, groupId, memberId)
            val memberName = resolveMemberName(profile.config, memberId)
            logStore.add(LogStore.LEVEL_INFO, "已保存手选：${group.name} → $memberName（连接后生效）")
        }
    }

    private suspend fun applyReload(
        session: ActiveSession,
        candidate: CompiledRuntime,
        commit: suspend () -> Unit = {},
    ): ReloadOutcome = withContext(NonCancellable) {
        fun current() = isEpochCurrent(session.epoch)
        suspend fun activate(runtime: CompiledRuntime) {
            ensureEpoch(session.epoch)
            bridge.stopClient()
            speedTester.beginSession()
            connections.clear()
            clearTraffic()
            _state.update { it.copy(groups = emptyList(), outbounds = emptyList(), status = null, statusAtMs = null) }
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
                if (restart) activate(session.compiled)
            },
        )
    }

    private suspend fun fullStopUnrecoverable(newReason: String, restoreReason: String) {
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
        _state.update { it.copy(status = status, statusAtMs = System.currentTimeMillis()) }
    }

    override fun onGroups(groups: List<CoreGroup>) {
        if (active == null) return
        _state.update { it.copy(groups = groups) }
    }

    override fun onOutbounds(items: List<CoreGroupItem>) {
        if (active == null) return
        _state.update { it.copy(outbounds = items) }
        speedTester.onOutbounds(items)
    }

    override fun onConnections(connections: List<CoreConnection>) {
        if (active == null) return
        this.connections.update(connections)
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
        val config = active?.profile?.config ?: repository.currentConfig.value ?: return null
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

    private fun updateNotification(s: RunState) {
        val svc = active?.service ?: return
        if (s.phase != ConnPhase.CONNECTING && s.phase != ConnPhase.CONNECTED) return
        val modeLabel = (s.activeMode ?: s.mode).label()
        val profile = s.runningProfileName ?: "未选择配置"
        val node = resolveActualNode(s)
        val title = if (s.phase == ConnPhase.CONNECTING) "正在连接…（${modeLabel}模式）" else "已连接 · ${modeLabel}模式"
        val text = buildString {
            append(profile)
            if (node != null) append(" · ").append(node)
        }
        runCatching { svc.updateNotification(notifications.build(title, text)) }
    }
}
