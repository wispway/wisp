package com.wisp.app.data

import com.wisp.app.service.network.NetworkEnvironment
import com.wisp.core.compile.ProbeOutboundSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Controls the isolated probe box lifecycle without touching the main VPN or its selections. */
interface ProbeSessionControl {
    suspend fun configure(outbounds: List<ProbeOutboundSpec>, signature: String)
    suspend fun reset()
    suspend fun release() = reset()
}

/**
 * Cross-profile manual connectivity scheduler (PRD §3.7 A, CONTRACT §12.2–12.3).
 *
 * One immutable catalog snapshot per run. Results are isolated by [ProbeNodeKey] and only
 * equivalent connections ([ProbeCatalogEntry.connectionHash]) share a single real HTTPS probe,
 * writing the outcome back to every source entry while keeping per-source counts. Concurrency
 * is capped below the slot count to leave headroom for business traffic and recovery.
 *
 * Nothing here mutates current profile, group selections, health policies or repositories.
 */
@OptIn(kotlinx.coroutines.FlowPreview::class)
class ConnectivityTester(
    private val scope: CoroutineScope,
    private val catalogProvider: suspend () -> ProbeCatalog,
    private val probe: NodeProbeClient,
    private val session: ProbeSessionControl,
    /** Returns null when reachable, or a short sanitized reason without any URL/credential. */
    private val addressChecker: suspend (String) -> String?,
    private val networkEnv: NetworkEnvironment? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    maxConcurrency: Int = 4,
    private val perAttemptTimeoutMs: Long = 5_000L,
    private val clock: () -> Long = System::currentTimeMillis,
    private val catalogChanges: Flow<Any?>? = null,
    private val onNodeMeasured: ((profileId: String, nodeId: String, ok: Boolean, latencyMs: Int?) -> Unit)? = null,
) {
    private val lock = Any()
    private val _ui = kotlinx.coroutines.flow.MutableStateFlow(ConnectivityUiState())
    val ui: kotlinx.coroutines.flow.StateFlow<ConnectivityUiState> = _ui.asStateFlow()

    private val semaphore = Semaphore(maxConcurrency.coerceIn(1, ProbeSlotLimit))
    private val addressSemaphore = Semaphore(2)
    private val lifecycleMutex = Mutex()

    private val catalogMutex = Mutex()
    private var sessionOwner: Long? = null // guarded by lifecycleMutex
    private var activeJob: Job? = null
    private var lastNetworkId: String? = networkEnv?.current()?.networkId
    private var started = false

    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
        }
        networkEnv?.registerCallback { onNetworkChanged(networkEnv.current()?.networkId) }
        scope.launch(ioDispatcher) { refreshCatalog() }
        if (catalogChanges != null) {
            scope.launch(ioDispatcher) {
                catalogChanges.map { Unit }.debounce(CATALOG_DEBOUNCE_MS).collectLatest { refreshCatalog() }
            }
        }
    }

    // Serialize reads *and* publication: a slow startup refresh must not replace a newer run snapshot.
    suspend fun refreshCatalog() {
        catalogMutex.withLock {
            val fresh = loadCatalog() ?: return
            synchronized(lock) { applyCatalogLocked(fresh) }
        }
    }

    private suspend fun loadCatalog(): ProbeCatalog? = try {
        withContext(ioDispatcher) { catalogProvider() }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }

    private fun applyCatalogLocked(fresh: ProbeCatalog) {
        val prev = _ui.value
        val old = prev.catalog.sources.associateBy { it.profileId }
        val unchanged = fresh.sources.filter { source ->
            val before = old[source.profileId]
            before != null && source.revision == before.revision && source.sourceUrl == before.sourceUrl
        }.mapTo(hashSetOf()) { it.profileId }
        _ui.value = prev.copy(
            catalog = fresh,
            // Finished node results are tied to effective parameters, not subscription metadata.
            results = prev.results.filter { (key, state) ->
                key in fresh.entryKeys && (state !is SpeedState.Testing || key.profileId in unchanged) &&
                    prev.catalog.relayConnections[key] == fresh.relayConnections[key]
            },
            addresses = prev.addresses.filterKeys { it in unchanged },
        )
    }

    fun testAll(): Boolean = requestRun(RunRequest.All)
    fun retryFailed(): Boolean = requestRun(RunRequest.FailedOnly)
    fun testProfile(profileId: String, nodeIds: List<String>? = null): Boolean =
        requestRun(RunRequest.ByProfile(profileId, nodeIds?.toSet()))
    fun testTargets(targets: Set<Pair<String, String>>): Boolean =
        if (targets.isEmpty()) false else requestRun(RunRequest.ByTargets(targets))
    fun testNode(profileId: String, nodeId: String): Boolean = testProfile(profileId, listOf(nodeId))

    fun cancel() = stopRun(networkChanged = false)
    fun onNetworkChanged(networkId: String? = null) = stopRun(networkChanged = true, networkId = networkId)

    private fun stopRun(networkChanged: Boolean, networkId: String? = null) {
        val job: Job?
        val runId: Long
        synchronized(lock) {
            val state = _ui.value
            if (networkChanged) {
                if (lastNetworkId == networkId) return
                lastNetworkId = networkId
            } else if (!state.running) return
            job = activeJob
            activeJob = null
            runId = state.runId
            _ui.value = if (networkChanged) {
                // Even a completed delay on Wi-Fi says nothing about the new mobile network.
                ConnectivityUiState(catalog = state.catalog, runId = runId, lastRunCancelled = state.running)
            } else state.finished(cancelled = true)
        }
        job?.cancel()
        if (job != null) scope.launch(ioDispatcher) { releaseSession(runId) }
    }

    private sealed interface RunRequest {
        data object All : RunRequest
        data object FailedOnly : RunRequest
        data class ByProfile(val profileId: String, val nodeIds: Set<String>?) : RunRequest
        data class ByTargets(val targets: Set<Pair<String, String>>) : RunRequest
    }

    private fun requestRun(request: RunRequest): Boolean {
        val job = synchronized(lock) {
            val prev = _ui.value
            if (prev.running) return false
            val id = prev.runId + 1
            val task = scope.launch(ioDispatcher, start = CoroutineStart.LAZY) { executeRun(id, request) }
            activeJob = task
            _ui.value = prev.copy(
                running = true, runId = id, lastRunCancelled = false, probeError = null,
                preparing = true, runKeys = emptySet(),
                testingOne = request is RunRequest.ByProfile && request.nodeIds?.size == 1,
                results = if (request == RunRequest.All) emptyMap() else prev.results,
                addresses = if (request == RunRequest.All) emptyMap() else prev.addresses,
            )
            task
        }
        job.start()
        return true
    }

    private fun current(id: Long): Boolean = _ui.value.let { it.running && it.runId == id }

    private class RunPlan(val entries: List<ProbeCatalogEntry>, val addresses: List<ProbeSourceGroup>)

    private suspend fun prepare(id: Long, request: RunRequest): RunPlan? = catalogMutex.withLock {
        val catalog = loadCatalog()
        synchronized(lock) {
            if (!current(id)) return null
            if (catalog == null) {
                _ui.value = _ui.value.copy(probeError = "无法读取配置")
                return null
            }
            applyCatalogLocked(catalog)
            val prev = _ui.value
            val entries = when (request) {
                RunRequest.All -> catalog.entries
                RunRequest.FailedOnly -> catalog.entries.filter { prev.results[it.key] is SpeedState.Failed }
                is RunRequest.ByProfile -> catalog.entries.filter { e ->
                    e.key.profileId == request.profileId && (request.nodeIds == null || e.key.nodeId in request.nodeIds)
                }
                is RunRequest.ByTargets -> catalog.entries.filter { e ->
                    (e.key.profileId to e.key.nodeId) in request.targets
                }
            }
            val sources = when (request) {
                RunRequest.All -> catalog.subscriptions
                RunRequest.FailedOnly -> catalog.subscriptions.filter { prev.addresses[it.profileId] is AddressCheckState.Failed }
                is RunRequest.ByProfile, is RunRequest.ByTargets -> emptyList()
            }
            _ui.value = prev.copy(
                preparing = false, runKeys = entries.mapTo(hashSetOf()) { it.key },
                results = prev.results + entries.associate { it.key to SpeedState.Testing },
                addresses = prev.addresses + sources.associate { it.profileId to AddressCheckState.Checking },
            )
            RunPlan(entries, sources)
        }
    }

    private suspend fun executeRun(id: Long, request: RunRequest) {
        var completed = false
        try {
            val plan = prepare(id, request) ?: return
            coroutineScope {
                for (source in plan.addresses) launch { addressSemaphore.withPermit { checkAddress(id, source) } }
                // Keep the Messenger payload and number of simultaneous native outbounds bounded.
                val groups = plan.entries.groupBy { it.connectionHash }.values
                for (batch in groups.chunked(MAX_OUTBOUNDS)) {
                    if (!current(id)) break
                    testBatch(id, batch)
                }
            }
            completed = true
        } finally {
            synchronized(lock) {
                if (current(id)) {
                    activeJob = null
                    _ui.value = _ui.value.finished(cancelled = !completed && _ui.value.probeError == null)
                }
            }
            withContext(NonCancellable) { releaseSession(id) }
        }
    }

    private fun ConnectivityUiState.finished(cancelled: Boolean) = copy(
        running = false, preparing = false, testingOne = false, runKeys = emptySet(), lastRunCancelled = cancelled,
        lastFinishedAtMs = if (!cancelled && probeError == null) clock() else lastFinishedAtMs,
        results = results.mapValues { (_, st) -> if (st is SpeedState.Testing) SpeedState.Cancelled else st },
        addresses = addresses.mapValues { (_, st) -> if (st is AddressCheckState.Checking) AddressCheckState.Cancelled else st },
    )

    private class AddressOutcome(val reason: String?)

    private suspend fun checkAddress(id: Long, source: ProbeSourceGroup) {
        val key = source.profileId
        if (!current(id) || _ui.value.addresses[key] !is AddressCheckState.Checking) return
        val outcome = try {
            withTimeoutOrNull(ADDRESS_CHECK_TIMEOUT_MS) {
                AddressOutcome(addressChecker(source.sourceUrl.orEmpty()))
            } ?: AddressOutcome("检查超时")
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            AddressOutcome("网络连接失败")
        }
        val result = outcome.reason?.let { AddressCheckState.Failed(sanitizeAddressReason(it)) }
            ?: AddressCheckState.Reachable
        synchronized(lock) {
            val state = _ui.value
            if (current(id) && state.addresses[key] is AddressCheckState.Checking) {
                _ui.value = state.copy(addresses = state.addresses + (key to result))
            }
        }
    }

    private suspend fun testBatch(id: Long, batch: List<List<ProbeCatalogEntry>>) {
        val outbounds = batch.map { group -> group.first().outboundSpec() }
        val signature = sha256Hex(batch.joinToString("|") { it.first().connectionHash })
        val configured = try {
            withTimeoutOrNull(CONFIGURE_TIMEOUT_MS) {
                lifecycleMutex.withLock {
                    if (!current(id)) return@withLock false
                    sessionOwner = id
                    session.reset()
                    session.configure(outbounds, signature)
                    true
                }
            } ?: false
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
        if (!configured) {
            publish(id, batch.flatten(), SpeedState.Failed, "测试服务启动失败")
            return
        }
        coroutineScope {
            for (group in batch) launch {
                semaphore.withPermit {
                    if (!current(id) || group.none { _ui.value.results[it.key] is SpeedState.Testing }) return@withPermit
                    val delay = try {
                        probe.testNode(group.first().outboundTag, NodeProbe.SPEED_TARGETS, perAttemptTimeoutMs)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    }
                    val result = if (delay != null && delay > 0) SpeedState.Success(delay, clock()) else SpeedState.Failed
                    publish(id, group, result)
                }
            }
        }
    }

    private fun publish(id: Long, entries: List<ProbeCatalogEntry>, result: SpeedState, error: String? = null) {
        val valid = synchronized(lock) {
            if (!current(id)) return
            val state = _ui.value
            // A refresh removes invalidated slots. Re-adding the same id cannot resurrect them.
            val matched = entries.filter { state.results[it.key] is SpeedState.Testing }
            if (matched.isEmpty()) return
            _ui.value = state.copy(
                results = state.results + matched.associate { it.key to result },
                probeError = error ?: state.probeError,
            )
            matched
        }
        // Only record real node reachability outcomes, never local probe-setup failures or cancellations.
        val callback = onNodeMeasured
        if (error == null && callback != null && (result is SpeedState.Success || result is SpeedState.Failed)) {
            val ok = result is SpeedState.Success
            val latency = (result as? SpeedState.Success)?.delayMs
            for (entry in valid) {
                runCatching { callback(entry.key.profileId, entry.key.nodeId, ok, latency) }
            }
        }
    }

    private suspend fun releaseSession(id: Long) {
        lifecycleMutex.withLock {
            // Cancellation and finally may arrive in either order, even after a new configure.
            if (sessionOwner != id) return
            sessionOwner = null
            runCatching { withTimeoutOrNull(SESSION_RELEASE_TIMEOUT_MS) { session.release() } }
        }
    }

    private fun sanitizeAddressReason(raw: String): String {
        val cleaned = Redactor.sanitize(raw).replace(Regex("(?i)https?://\\S*"), "订阅地址").trim()
        return cleaned.ifBlank { "地址不可达" }.take(80)
    }

    companion object {
        private const val ProbeSlotLimit = 4
        private const val MAX_OUTBOUNDS = 96
        private const val ADDRESS_CHECK_TIMEOUT_MS = 8_000L
        private const val CONFIGURE_TIMEOUT_MS = 30_000L
        private const val SESSION_RELEASE_TIMEOUT_MS = 8_000L
        private const val CATALOG_DEBOUNCE_MS = 200L
    }
}
