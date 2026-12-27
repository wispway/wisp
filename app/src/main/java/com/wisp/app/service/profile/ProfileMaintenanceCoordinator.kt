package com.wisp.app.service.profile

import android.app.Application
import com.wisp.app.data.AutoUpdatePrefs
import com.wisp.app.data.CachedResource
import com.wisp.app.data.GroupStrategyStore
import com.wisp.app.data.LogStore
import com.wisp.app.data.MaintenanceStore
import com.wisp.app.data.NodePrefsStore
import com.wisp.app.data.NodeQualityStore
import com.wisp.app.data.PrepareOutcome
import com.wisp.app.data.PreparedProfile
import com.wisp.app.data.ProfileRepository
import com.wisp.app.data.Redactor
import com.wisp.app.data.ReminderPolicy
import com.wisp.app.data.RuntimeSlot
import com.wisp.app.data.SelectionResult
import com.wisp.app.data.SettingsResolver
import com.wisp.app.data.SettingsStore
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.data.TemporaryRuleStore
import com.wisp.app.service.AutoUpdateScheduler
import com.wisp.app.service.ErrorCatalog
import com.wisp.app.service.ImportOutcomeMapper
import com.wisp.app.service.MaintenanceNotification
import com.wisp.app.service.ReloadOutcome
import com.wisp.app.service.RunState
import com.wisp.app.service.UpdateUi
import com.wisp.app.service.isOnWifi
import com.wisp.app.service.policy.AttachedNodeCoordinator
import com.wisp.core.policy.AttachedImpactSummary
import com.wisp.app.service.savePlan
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ImportReport
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Cohesive subscription & profile lifecycle coordinator extracted from [com.wisp.app.service.RunController] (v1.6.0).
 * Owns profile import, manual/background subscription refresh, resource retry, pending update staging & promotion,
 * subscription reminders, and profile rename/delete while delegating active kernel reloads back to [Host].
 */
internal class ProfileMaintenanceCoordinator(
    private val app: Application,
    private val scope: CoroutineScope,
    private val repository: ProfileRepository,
    private val settingsStore: SettingsStore,
    private val logStore: LogStore,
    private val maintenanceStore: MaintenanceStore,
    private val autoUpdateScheduler: AutoUpdateScheduler,
    private val maintenanceNotifications: MaintenanceNotification,
    private val groupStrategyStore: GroupStrategyStore?,
    private val temporaryRuleStore: TemporaryRuleStore?,
    private val customRuleSetService: com.wisp.app.data.CustomRuleSetService?,
    private val nodeQualityStore: NodeQualityStore?,
    private val profileWrites: Mutex,
    private val gate: Mutex,
    private val attachedNodes: AttachedNodeCoordinator,
    private val host: Host,
) {
    internal interface Host {
        val state: MutableStateFlow<RunState>
        fun isTransitionBusy(): Boolean
        fun isRunningProfile(profileId: String): Boolean
        fun isConnectedTo(profileId: String): Boolean
        fun isInstalled(pkg: String): Boolean
        suspend fun reconcileUpdate(next: WispConfig, settings: com.wisp.app.data.AppSettings, previous: WispConfig?): SelectionResult
        suspend fun migrateRemappedIds(profileId: String, selection: SelectionResult)
        suspend fun reloadRunningProfile(
            profileId: String,
            config: WispConfig,
            manifest: List<CachedResource>,
            effective: EffectiveSettings,
            selection: SelectionResult,
            prepared: PreparedProfile? = null,
            commit: suspend () -> Unit,
        ): ReloadOutcome
        suspend fun onProfileRenamed(profileId: String, newName: String)
        suspend fun onSourceProfileUpdated(profileId: String)
        suspend fun onProfileDeleted(profileId: String)
        suspend fun disconnectAndWait()
        suspend fun refreshCustomRuleSets(profileId: String, onlyAuto: Boolean)
        suspend fun fullStopUnrecoverable(newReason: String, restoreReason: String)
    }

    private val reminderGate = Mutex()

    suspend fun evaluateReminders(profileId: String) {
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
        host.state.update { s ->
            if (profileId !in s.updates && repository.index.value.profiles.none { it.id == profileId }) s
            else if (s.updates[profileId]?.busy == true) s
            else s.copy(updates = s.updates + (profileId to result))
        }
    }

    private fun clearUpdateResult(profileId: String) {
        host.state.update { s ->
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
                if (!stillWanted() || host.state.value.updates[profileId]?.busy == true) return@withLock
                try {
                    when (val outcome = repository.prepareUpdate(profileId, null)) {
                        is PrepareOutcome.Failed -> {
                            if (!stillWanted()) return@withLock
                            outcome.profileId?.let { pid ->
                                runCatching {
                                    repository.updateMetadataOnFailure(
                                        pid, outcome.updatedUserinfo, outcome.refreshUserinfo,
                                        outcome.updatedNotices, outcome.webPageUrl,
                                    )
                                }
                                runCatching { evaluateReminders(pid) }
                            }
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
                                gate.withLock publish@{
                                    if (!stillWanted()) return@publish
                                    val settings = settingsStore.current()
                                    if (!stillWanted()) return@publish
                                    val isCurrent = repository.index.value.currentId == profileId
                                    val runningThis = isCurrent && host.isRunningProfile(profileId)
                                    val needsReview = !attachedNodes.updateImpact(profileId, prepared.config).isEmpty
                                    if (!stillWanted()) return@publish
                                    if (runningThis || needsReview) {
                                        if (!repository.stagePending(prepared, requiresConfirmation = needsReview)) {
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
                                        val sel = host.reconcileUpdate(prepared.config, settings, previous)
                                        if (!stillWanted()) return@publish
                                        repository.promote(prepared, sel)
                                        host.migrateRemappedIds(profileId, sel)
                                        if (isCurrent) host.state.update { it.copy(missingNodeNotice = sel.missingNodeNotice) }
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
                                        host.onSourceProfileUpdated(profileId)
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
        runCatching { host.refreshCustomRuleSets(profileId = profileId, onlyAuto = true) }
    }

    /** Saves one profile's auto-update plan, replacing its single scheduled job. */
    suspend fun setAutoUpdate(profileId: String, change: (AutoUpdatePrefs) -> AutoUpdatePrefs): Boolean =
        gate.withLock {
            val summary = repository.index.value.profiles.firstOrNull { it.id == profileId }
            if (summary?.sourceUrl.isNullOrBlank()) return@withLock false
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
    fun applyPending(profileId: String, revision: String, reviewed: AttachedImpactSummary) {
        scope.launch {
            if (host.isTransitionBusy()) return@launch
            withContext(Dispatchers.Main.immediate) {
                profileWrites.withLock {
                    gate.withLock {
                        applyPendingLocked(profileId, revision, reviewed)
                    }
                }
            }
        }
    }

    private suspend fun applyPendingLocked(profileId: String, revision: String, reviewed: AttachedImpactSummary) {
        val payload = repository.loadPending(profileId)
        if (payload == null) {
            repository.clearPending(profileId, revision)
            host.state.update { it.copy(banner = "没有可应用的更新") }
            return
        }
        if (payload.pending.revision != revision || attachedNodes.updateImpact(profileId, payload.config) != reviewed) {
            host.state.update { it.copy(banner = "更新内容或引用已变化，请重新查看配置详情") }
            return
        }
        val settings = settingsStore.current()
        val eff = SettingsResolver.effectiveSettings(payload.config, settings, host::isInstalled, app.packageName)
        if (eff.perAppMode == PerAppMode.ALLOW && eff.allowPackages.isEmpty()) {
            host.state.update { it.copy(error = ErrorCatalog.describe(Codes.E_APP_001)) }
            return
        }
        val previousConfig = repository.loadProfile(profileId, applyPrefs = false)?.config
        val selRes = host.reconcileUpdate(payload.config, settings, previousConfig)
        if (!host.isConnectedTo(profileId)) {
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
            if (!repository.promotePending(profileId, payload.pending.revision, confirmed = true)) {
                host.state.update { it.copy(error = ErrorCatalog.describe(Codes.E_APP_003, "待应用更新未能保存")) }
                return
            }
            host.migrateRemappedIds(profileId, selRes)
            if (selRes.changed) runCatching { settingsStore.replaceSelections(profileId, selRes.selections) }
            clearUpdateResult(profileId)
            val isCurrent = repository.index.value.currentId == profileId
            host.state.update {
                it.copy(
                    banner = if (isCurrent) "已应用更新，下次连接生效" else "已应用更新",
                    missingNodeNotice = if (isCurrent) selRes.missingNodeNotice else it.missingNodeNotice,
                )
            }
            logStore.add(LogStore.LEVEL_INFO, "已应用更新：${payload.config.name}")
            evaluateReminders(profileId)
            host.onSourceProfileUpdated(profileId)
            return
        }
        val expected = payload.pending.revision
        val ro = try {
            host.reloadRunningProfile(
                profileId = profileId,
                config = payload.config,
                manifest = payload.manifest,
                effective = eff,
                selection = selRes,
            ) {
                val ok = repository.promotePending(profileId, expected, confirmed = true)
                check(ok) { "待应用更新已失效" }
                host.migrateRemappedIds(profileId, selRes)
                if (selRes.changed) runCatching { settingsStore.replaceSelections(profileId, selRes.selections) }
            }
        } catch (t: Throwable) {
            pendingFailed(t)
            return
        }
        when (ro) {
            ReloadOutcome.Success -> {
                clearUpdateResult(profileId)
                logStore.add(LogStore.LEVEL_INFO, "已应用更新并重新加载：${payload.config.name}")
                evaluateReminders(profileId)
                host.onSourceProfileUpdated(profileId)
            }
            is ReloadOutcome.FailedRestored -> {
                host.state.update {
                    it.copy(
                        error = ErrorCatalog.describe(Codes.E_CORE_006, ro.reason),
                        banner = "应用待更新失败，已恢复当前配置",
                    )
                }
                logStore.add(LogStore.LEVEL_WARN, "应用待更新失败，仍使用当前配置：${Redactor.sanitize(ro.reason)}")
            }
            is ReloadOutcome.FailedUnrecoverable -> host.fullStopUnrecoverable(ro.newReason, ro.restoreReason)
        }
    }

    private fun pendingFailed(t: Throwable) {
        host.state.update {
            it.copy(
                error = ErrorCatalog.describe(Codes.E_CORE_002, t.message),
                banner = "待应用更新校验失败，仍使用当前配置",
            )
        }
        logStore.add(LogStore.LEVEL_WARN, "待应用更新校验失败：${Redactor.sanitize(t.message ?: t.javaClass.simpleName)}")
    }

    /** Drops the staged background update without touching the running session. */
    fun discardPending(profileId: String, revision: String) {
        scope.launch {
            profileWrites.withLock {
                if (repository.clearPending(profileId, revision)) {
                    host.state.update { it.copy(banner = "已忽略更新") }
                    logStore.add(LogStore.LEVEL_INFO, "已忽略待应用更新")
                }
            }
        }
    }

    suspend fun updateProfile(id: String, replacementText: String?): ImportReport =
        changeProfile { repository.prepareUpdate(id, replacementText) }

    fun startRefresh(id: String, resourceRetry: Boolean) {
        scope.launch {
            if (host.state.value.updates[id]?.busy == true) return@launch
            val pending = UpdateUi(id, busy = true, resourceRetry = resourceRetry)
            host.state.update { it.copy(updates = it.updates + (id to pending)) }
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
            host.state.update { if (it.updates[id] === pending) it.copy(updates = it.updates + (id to result)) else it }
            if (result.ok == true) {
                if (!resourceRetry) runCatching { evaluateReminders(id) }
                delay(2_500L)
                host.state.update { if (it.updates[id] === result) it.copy(updates = it.updates - id) else it }
            }
        }
    }

    suspend fun importProfile(
        text: String,
        name: String?,
        sourceUrl: String?,
        userinfo: SubscriptionUserinfo? = null,
        refreshUserinfo: Boolean = false,
        contentType: String? = null,
        headerAnnounce: String? = null,
        headerWebUrl: String? = null,
        suggestedIntervalHours: Int? = null,
        vaultEntry: com.wisp.core.sync.VaultProfileEntry? = null,
    ): ImportReport =
        changeProfile {
            repository.prepareNew(text, name, sourceUrl, userinfo, refreshUserinfo, contentType, headerAnnounce, headerWebUrl, suggestedIntervalHours, vaultEntry)
        }

    private suspend fun changeProfile(prepare: suspend () -> PrepareOutcome): ImportReport =
        withContext(Dispatchers.Main.immediate) {
            profileWrites.withLock {
                try {
                    when (val outcome = prepare()) {
                        is PrepareOutcome.Failed -> {
                            outcome.profileId?.let { pid ->
                                runCatching {
                                    repository.updateMetadataOnFailure(
                                        pid, outcome.updatedUserinfo, outcome.refreshUserinfo,
                                        outcome.updatedNotices, outcome.webPageUrl,
                                    )
                                }
                                runCatching { evaluateReminders(pid) }
                            }
                            ImportReport(false, warnings = outcome.warnings, errors = outcome.errors)
                        }
                        is PrepareOutcome.Unchanged -> {
                            gate.withLock { repository.markUnchanged(outcome) }
                            val staged = outcome.pendingKept && repository.index.value.profiles
                                .firstOrNull { it.id == outcome.profileId }?.pendingUpdate?.requiresConfirmation == true
                            ImportReport(true, profileId = outcome.profileId, warnings = outcome.warnings, pendingConfirmation = staged)
                        }
                        is PrepareOutcome.Ready -> {
                            val candidate = outcome.prepared
                            try {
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
        if (prepared.baseRevision != null && !prepared.resourceRetry && !attachedNodes.updateImpact(id, prepared.config).isEmpty) {
            check(repository.stagePending(prepared, requiresConfirmation = true)) { "待确认更新保存失败" }
            host.state.update { it.copy(banner = "更新会影响附加节点，请在配置详情中确认") }
            return repository.reportFor(prepared).copy(pendingConfirmation = true)
        }
        val settings = settingsStore.current()
        val previousConfig = repository.loadProfile(id, applyPrefs = false)?.config
        val sel = host.reconcileUpdate(prepared.config, settings, previousConfig)
        val report = repository.reportFor(prepared).copy(warnings = prepared.warnings + sel.warnings.map {
            Diagnostic(Codes.W_IMPORT_SELECTION_INVALID, "groups", it)
        })
        if (!host.isRunningProfile(id)) {
            repository.promote(prepared, sel)
            host.migrateRemappedIds(id, sel)
            if (repository.index.value.currentId == id) {
                host.state.update { it.copy(missingNodeNotice = sel.missingNodeNotice) }
            }
            host.onSourceProfileUpdated(id)
            logStore.add(LogStore.LEVEL_INFO, "已保存配置：${prepared.config.name}")
            return report
        }
        fun failure(code: String, message: String): ImportReport {
            val diagnostic = Diagnostic(code, "runtime", Redactor.sanitize(message), Diagnostic.SEV_ERROR)
            logStore.add(LogStore.LEVEL_ERROR, diagnostic.message)
            return report.copy(ok = false, errors = listOf(diagnostic))
        }
        val eff = SettingsResolver.effectiveSettings(prepared.config, settings, host::isInstalled, app.packageName)
        if (eff.perAppMode == PerAppMode.ALLOW && eff.allowPackages.isEmpty()) {
            return failure(Codes.E_APP_001, "没有有效的所选应用，未更新运行配置")
        }
        val result = try {
            host.reloadRunningProfile(
                profileId = id,
                config = prepared.config,
                manifest = prepared.manifest,
                effective = eff,
                selection = sel,
                prepared = prepared,
            ) {
                repository.promote(prepared, sel)
                host.migrateRemappedIds(id, sel)
            }
        } catch (_: CancellationException) {
            return if (repository.isCommitted(prepared)) report else failure(Codes.E_CORE_006, "连接已结束，未更新配置")
        } catch (e: Exception) {
            return failure(Codes.E_CORE_002, "配置编译失败，已保留旧版本")
        }
        return when (result) {
            ReloadOutcome.Success -> {
                logStore.add(LogStore.LEVEL_INFO, "当前配置已更新并生效：${prepared.config.name}")
                host.onSourceProfileUpdated(id)
                report
            }
            is ReloadOutcome.FailedRestored -> failure(Codes.E_CORE_006, "配置更新失败，已恢复旧版本：${result.reason}")
            is ReloadOutcome.FailedUnrecoverable -> {
                host.fullStopUnrecoverable(result.newReason, result.restoreReason)
                failure(Codes.E_APP_004, "配置更新和旧版本恢复均失败：${result.newReason}；${result.restoreReason}")
            }
        }
    }

    suspend fun renameProfile(id: String, newName: String): Boolean = profileWrites.withLock {
        gate.withLock {
            val ok = repository.renameProfile(id, newName)
            if (ok) {
                host.onProfileRenamed(id, newName)
                logStore.add(LogStore.LEVEL_INFO, "配置已重命名")
            }
            ok
        }
    }

    suspend fun deleteProfile(id: String): String? = profileWrites.withLock {
        if (repository.index.value.currentId == id) host.disconnectAndWait()
        gate.withLock {
            check(!host.isRunningProfile(id)) { "配置正在使用中" }
            val removedSets = repository.exposePolicyStore().customRuleSets().filter { it.profileId == id }
            val next = repository.deleteProfile(id)
            runCatching { removedSets.forEach { customRuleSetService?.deleteCache(it.id) } }
            runCatching { groupStrategyStore?.clearForProfile(id) }
            runCatching { temporaryRuleStore?.clearForProfile(id) }
            runCatching { nodeQualityStore?.clearProfile(id) }
            val prefs = maintenanceStore.get(id)
            if (prefs.jobId != 0) runCatching { autoUpdateScheduler.cancel(prefs.jobId) }
            runCatching { maintenanceStore.removeProfile(id) }
            host.state.update { it.copy(banner = "配置已删除", updates = it.updates - id) }
            host.onProfileDeleted(id)
            logStore.add(LogStore.LEVEL_INFO, "已删除配置")
            next
        }
    }
}
