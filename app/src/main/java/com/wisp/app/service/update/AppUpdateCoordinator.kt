package com.wisp.app.service.update

import com.wisp.app.BuildConfig
import com.wisp.app.data.AppUpdateClient
import com.wisp.app.data.UpdateCheckResult
import com.wisp.app.data.UpdateReleaseInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class AppUpdateUiState(
    val checking: Boolean = false,
    val upToDate: Boolean = false,
    val availableRelease: UpdateReleaseInfo? = null,
    val dialogRelease: UpdateReleaseInfo? = null,
    val forceDialog: Boolean = false,
    val manualError: String? = null,
)

/** Persistence hooks for [AppUpdateCoordinator] (easily faked in JVM unit tests). */
interface UpdatePreferencePort {
    suspend fun lastCheckedAtMs(): Long
    suspend fun dismissedVersion(): String?
    suspend fun recordCheckedAt(atMs: Long)
    suspend fun setDismissedVersion(versionName: String)
}

/**
 * Single source of truth for BOTH active background update detection and manual About-page
 * "检查更新" (v1.7.0):
 * - Deduplicates concurrent active/manual requests.
 * - Active checks run silently after launch delay and once on first VPN connect (if not yet
 *   succeeded this session), respecting a 24-hour cooldown and prompting at most once per version.
 * - Mandatory updates (`minSupportedVersion` / server `forceUpdate`) ignore dismissal and keep
 *   the dialog non-dismissible while keeping any running VPN alive for fast proxied download.
 * - Manual checks always ignore cooldown and prior dismissal, and surface error messages clearly.
 */
class AppUpdateCoordinator(
    private val scope: CoroutineScope,
    private val client: AppUpdateClient,
    private val prefs: UpdatePreferencePort,
    private val currentVersion: String = BuildConfig.VERSION_NAME,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
) {
    private val _state = MutableStateFlow(AppUpdateUiState())
    val state: StateFlow<AppUpdateUiState> = _state.asStateFlow()

    private val lock = Mutex()
    private var inFlight: CompletableDeferred<UpdateCheckResult>? = null
    @Volatile
    private var succeededThisSession = false
    @Volatile
    private var started = false
    @Volatile
    private var lastDismissedInMemory: String? = null

    /**
     * Starts active background monitoring:
     * 1. Delayed check 4s after launch (never blocks cold-start rendering).
     * 2. If the first check failed (e.g. domestic network before VPN connected), quietly re-checks
     *    2.5s after the first transition to VPN connected so updates ride the active proxy node.
     */
    fun start(vpnConnectedFlow: Flow<Boolean>, launchDelayMs: Long = 4_000L, postVpnDelayMs: Long = 2_500L) {
        if (started) return
        started = true
        scope.launch {
            delay(launchDelayMs)
            checkAutomatically()
        }
        scope.launch {
            var postVpnTriggered = false
            vpnConnectedFlow.distinctUntilChanged().collect { connected ->
                if (connected && !succeededThisSession && !postVpnTriggered) {
                    postVpnTriggered = true
                    delay(postVpnDelayMs)
                    if (!succeededThisSession) checkAutomatically()
                }
            }
        }
    }

    /** Silent active check: respects 24h cooldown, prompts at most once per optional version, never shows errors. */
    suspend fun checkAutomatically(): UpdateCheckResult? {
        val now = clockMs()
        val lastAt = runCatching { prefs.lastCheckedAtMs() }.getOrDefault(0L)
        if (lastAt > 0L && now - lastAt < cooldownMs) {
            return null
        }
        val res = runDeduplicatedCheck(showBusy = false)
        applyResult(res, manual = false)
        return res
    }

    /** User-triggered check from About screen: ignores cooldown & prior dismissal, shows errors cleanly. */
    fun checkManually() {
        scope.launch {
            val res = runDeduplicatedCheck(showBusy = true)
            applyResult(res, manual = true)
        }
    }

    /** Dismisses an optional update dialog and records the version so it won't auto-prompt again. */
    fun dismissDialog() {
        val current = _state.value
        val rel = current.dialogRelease ?: return
        if (current.forceDialog) return
        lastDismissedInMemory = rel.versionName
        _state.update { it.copy(dialogRelease = null, forceDialog = false) }
        scope.launch {
            runCatching { prefs.setDismissedVersion(rel.versionName) }
        }
    }

    fun consumeManualError() {
        _state.update { it.copy(manualError = null) }
    }

    private suspend fun runDeduplicatedCheck(showBusy: Boolean): UpdateCheckResult {
        val deferred: CompletableDeferred<UpdateCheckResult>
        val isOwner: Boolean
        lock.withLock {
            if (showBusy) _state.update { it.copy(checking = true, upToDate = false, manualError = null) }
            val existing = inFlight
            if (existing != null) {
                deferred = existing
                isOwner = false
            } else {
                deferred = CompletableDeferred()
                inFlight = deferred
                isOwner = true
            }
        }
        if (!isOwner) {
            val res = deferred.await()
            if (showBusy) _state.update { it.copy(checking = false) }
            return res
        }
        return try {
            val res = client.checkLatest(currentVersion)
            deferred.complete(res)
            res
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            lock.withLock {
                if (inFlight === deferred) inFlight = null
                _state.update { it.copy(checking = false) }
            }
        }
    }

    private suspend fun applyResult(result: UpdateCheckResult, manual: Boolean) {
        when (result) {
            is UpdateCheckResult.UpToDate -> {
                succeededThisSession = true
                runCatching { prefs.recordCheckedAt(clockMs()) }
                _state.update {
                    it.copy(
                        upToDate = manual || it.upToDate,
                        availableRelease = null,
                        dialogRelease = null,
                        forceDialog = false,
                        manualError = null,
                    )
                }
            }
            is UpdateCheckResult.Available -> {
                succeededThisSession = true
                runCatching { prefs.recordCheckedAt(clockMs()) }
                val rel = result.release
                val force = rel.isForceRequiredFor(currentVersion)
                val persisted = runCatching { prefs.dismissedVersion() }.getOrNull()
                val alreadyDismissed = lastDismissedInMemory == rel.versionName || persisted == rel.versionName
                val shouldOpen = manual || force || !alreadyDismissed
                _state.update {
                    it.copy(
                        upToDate = false,
                        availableRelease = rel,
                        dialogRelease = if (shouldOpen) rel else it.dialogRelease,
                        forceDialog = if (shouldOpen) force else it.forceDialog,
                        manualError = null,
                    )
                }
            }
            is UpdateCheckResult.Error -> {
                if (manual) {
                    _state.update { it.copy(manualError = result.message) }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 24L * 60L * 60L * 1000L
    }
}
