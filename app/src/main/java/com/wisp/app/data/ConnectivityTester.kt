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
import kotlinx.coroutines.async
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
) {
    private val lock = Any()
    private val _ui = kotlinx.coroutines.flow.MutableStateFlow(ConnectivityUiState())
    val ui: kotlinx.coroutines.flow.StateFlow<ConnectivityUiState> = _ui.asStateFlow()

    private val semaphore = Semaphore(maxConcurrency.coerceIn(1, ProbeSlotLimit))
    private val addressSemaphore = Semaphore(2)
    private val lifecycleMutex = Mutex()

    private var epoch = 0L
    private var runSeq = 0L
    private var activeRunId = 0L
    private var activeJob: Job? = null
    private var startingRunId: Long? = null
    private val keyTokens = HashMap<ProbeNodeKey, Long>()
    private val addressTokens = HashMap<String, Long>()
    private val addressUrls = HashMap<String, String>()
    private var lastNetworkId: String? = networkEnv?.current()?.networkId
    private var started = false

    /** Starts catalog watching and underlying-network change observation. Idempotent. */
    fun start() {
        val shouldStart = synchronized(lock) {
            if (started) false else {
                started = true
                true
            }
        }
        if (!shouldStart) return
        networkEnv?.registerCallback { onNetworkCallback() }
        scope.launch {
            runCatching { refreshCatalog() }
        }
        if (catalogChanges != null) {
            scope.launch {
                catalogChanges
                    .map { Unit }
                    .debounce(CATALOG_DEBOUNCE_MS)
                    .collectLatest { runCatching { refreshCatalog() } }
            }
        }
    }

    /** Loads a fresh catalog snapshot; preserves results that still match exact parameter keys. */
    suspend fun refreshCatalog() {
        val fresh = try {
            withContext(ioDispatcher) { catalogProvider() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return
        }
        synchronized(lock) {
            applyCatalogLocked(fresh)
        }
    }

    /** Tests every node of every imported source plus subscription URL reachability. */
    fun testAll(): Boolean = requestRun(RunRequest.All, ignoreIfBusy = true)

    /** Retries failed nodes (and failed subscription URLs) only. */
    fun retryFailed(): Boolean = requestRun(RunRequest.FailedOnly, ignoreIfBusy = true)

    /** Tests all (or selected) nodes of one profile without switching to that profile. */
    fun testProfile(profileId: String, nodeIds: List<String>? = null): Boolean =
        requestRun(RunRequest.ByProfile(profileId, nodeIds?.toSet()), ignoreIfBusy = true)

    /** Single-node test; reuses an already-running test of the same entry instead of duplicating it. */
    fun testNode(profileId: String, nodeId: String): Boolean {
        val current = _ui.value
        val alreadyTesting = current.catalog.entries.any { entry ->
            entry.key.profileId == profileId && entry.key.nodeId == nodeId &&
                current.results[entry.key] is SpeedState.Testing
        }
        if (alreadyTesting) return false
        return requestRun(RunRequest.ByProfile(profileId, setOf(nodeId)), ignoreIfBusy = false)
    }

    /** Cancels in-flight work immediately; late results are blocked by epoch and key tokens. */
    fun cancel() {
        val job: Job?
        synchronized(lock) {
            if (!runningLocked() && startingRunId == null) return
            epoch++
            startingRunId = null
            job = activeJob
            activeJob = null
            keyTokens.clear()
            addressTokens.clear()
            val nextResults = _ui.value.results.mapValues { (_, st) ->
                if (st is SpeedState.Testing) SpeedState.Cancelled else st
            }
            val nextAddresses = _ui.value.addresses.mapValues { (_, st) ->
                if (st is AddressCheckState.Checking) AddressCheckState.Cancelled else st
            }
            _ui.value = _ui.value.copy(
                results = nextResults,
                addresses = nextAddresses,
                running = false,
                lastRunCancelled = true,
            )
        }
        job?.cancel()
        releaseSessionInBackground()
    }

    /** Test/host hook for underlying network switch: blocks old writes and stops in-flight probes. */
    fun onNetworkChanged(networkId: String? = null) {
        val resolvedId = if (networkId != null) networkId else networkEnv?.current()?.networkId
        val job: Job?
        synchronized(lock) {
            if (resolvedId != null && resolvedId == lastNetworkId && networkId != null) return
            lastNetworkId = resolvedId
            if (!runningLocked() && startingRunId == null) return
            epoch++
            startingRunId = null
            job = activeJob
            activeJob = null
            keyTokens.clear()
            addressTokens.clear()
            val nextResults = _ui.value.results.mapValues { (_, st) ->
                if (st is SpeedState.Testing) SpeedState.Cancelled else st
            }
            val nextAddresses = _ui.value.addresses.mapValues { (_, st) ->
                if (st is AddressCheckState.Checking) AddressCheckState.Cancelled else st
            }
            _ui.value = _ui.value.copy(
                results = nextResults,
                addresses = nextAddresses,
                running = false,
                lastRunCancelled = true,
            )
        }
        job?.cancel()
        releaseSessionInBackground()
    }

    private fun onNetworkCallback() {
        val id = networkEnv?.current()?.networkId
        synchronized(lock) {
            if (id == lastNetworkId) return
        }
        onNetworkChanged(id)
    }

    private fun runningLocked(): Boolean = _ui.value.running

    private sealed interface RunRequest {
        data object All : RunRequest
        data object FailedOnly : RunRequest
        data class ByProfile(val profileId: String, val nodeIds: Set<String>?) : RunRequest
    }

    private fun requestRun(request: RunRequest, ignoreIfBusy: Boolean): Boolean {
        val job: Job
        val jobEpoch: Long
        val myRunId: Long
        synchronized(lock) {
            if ((runningLocked() || startingRunId != null) && ignoreIfBusy) return false
            // Supersede any in-flight run cleanly.
            activeJob?.cancel()
            activeJob = null
            keyTokens.clear()
            addressTokens.clear()
            epoch++
            jobEpoch = epoch
            runSeq++
            myRunId = runSeq
            startingRunId = myRunId
            // Publish busy synchronously so callers/UI observing right after testAll() never see a false idle gap.
            _ui.value = _ui.value.copy(running = true, runId = myRunId, lastRunCancelled = false, probeError = null)
            val lazyJob = scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
                executeRun(myRunId, jobEpoch, request)
            }
            activeJob = lazyJob
            job = lazyJob
        }
        job.start()
        return true
    }

    private fun applyCatalogLocked(fresh: ProbeCatalog) {
        val prev = _ui.value
        val keys = fresh.entryKeys
        val prunedResults = prev.results.filterKeys { it in keys }
        val subscriptions = fresh.subscriptions.associateBy { it.profileId }
        val prunedAddresses = prev.addresses.filterKeys { id -> subscriptions.containsKey(id) }.toMutableMap()
        val removed = addressUrls.keys.filter { it !in subscriptions.keys }
        removed.forEach { addressUrls.remove(it) }
        for ((id, source) in subscriptions) {
            val url = source.sourceUrl.orEmpty()
            if (addressUrls[id] != url) {
                addressUrls[id] = url
                prunedAddresses.remove(id)
            }
        }
        _ui.value = prev.copy(catalog = fresh, results = prunedResults, addresses = prunedAddresses)
    }

    private class AddressOutcome(val reason: String?)

    private suspend fun executeRun(myRunId: Long, runEpoch: Long, request: RunRequest) {
        var finishedNormally = false
        try {
            val catalog = try {
                withContext(ioDispatcher) { catalogProvider() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (catalog == null) {
                synchronized(lock) {
                    if (epoch == runEpoch && startingRunId == myRunId) {
                        startingRunId = null
                        _ui.value = _ui.value.copy(running = false, probeError = "读取配置列表失败，请重试")
                    }
                }
                return
            }

            val plan: RunPlan = synchronized(lock) {
                if (epoch != runEpoch || startingRunId != myRunId) return@synchronized null
                applyCatalogLocked(catalog)
                val prevResults = _ui.value.results
                val targetKeys: Set<ProbeNodeKey> = when (request) {
                    is RunRequest.All -> catalog.entryKeys
                    is RunRequest.FailedOnly -> prevResults.filter { (k, st) ->
                        k in catalog.entryKeys && st is SpeedState.Failed
                    }.keys
                    is RunRequest.ByProfile -> catalog.entries.filter { e ->
                        e.key.profileId == request.profileId &&
                            (request.nodeIds == null || e.key.nodeId in request.nodeIds)
                    }.map { it.key }.toSet()
                }
                val addressSources: List<ProbeSourceGroup> = when (request) {
                    is RunRequest.All -> catalog.subscriptions.filter { !it.sourceUrl.isNullOrBlank() }
                    is RunRequest.FailedOnly -> catalog.subscriptions.filter {
                        !it.sourceUrl.isNullOrBlank() && _ui.value.addresses[it.profileId] is AddressCheckState.Failed
                    }
                    is RunRequest.ByProfile -> emptyList()
                }

                if (targetKeys.isEmpty() && addressSources.isEmpty()) {
                    startingRunId = null
                    _ui.value = _ui.value.copy(running = false, lastRunCancelled = false)
                    return@synchronized null
                }

                val nextResults = _ui.value.results.toMutableMap()
                // Any superseded Testing rows not part of this run stop spinning immediately.
                for ((k, st) in nextResults.toMap()) {
                    if (st is SpeedState.Testing && k !in targetKeys) nextResults[k] = SpeedState.Cancelled
                }
                keyTokens.clear()
                for (key in targetKeys) {
                    nextResults[key] = SpeedState.Testing
                    keyTokens[key] = myRunId
                }
                val nextAddresses = _ui.value.addresses.toMutableMap()
                addressTokens.clear()
                for (source in addressSources) {
                    nextAddresses[source.profileId] = AddressCheckState.Checking
                    addressTokens[source.profileId] = myRunId
                    addressUrls[source.profileId] = source.sourceUrl.orEmpty()
                }
                startingRunId = null
                activeRunId = myRunId
                _ui.value = _ui.value.copy(
                    catalog = catalog,
                    results = nextResults,
                    addresses = nextAddresses,
                    running = true,
                    runId = myRunId,
                    lastRunCancelled = false,
                    probeError = null,
                )
                RunPlan(targetKeys, addressSources)
            } ?: return

            coroutineScope {
                val addressJobs = plan.addressSources.map { source ->
                    launch {
                        addressSemaphore.withPermit {
                            val outcome = try {
                                withTimeoutOrNull(ADDRESS_CHECK_TIMEOUT_MS) {
                                    AddressOutcome(addressChecker(source.sourceUrl.orEmpty()))
                                } ?: AddressOutcome("检查超时")
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                AddressOutcome("网络连接失败")
                            }
                            synchronized(lock) {
                                if (epoch == runEpoch && addressTokens[source.profileId] == myRunId) {
                                    val map = _ui.value.addresses.toMutableMap()
                                    map[source.profileId] = if (outcome.reason == null) {
                                        AddressCheckState.Reachable
                                    } else {
                                        AddressCheckState.Failed(sanitizeAddressReason(outcome.reason))
                                    }
                                    _ui.value = _ui.value.copy(addresses = map)
                                    addressTokens.remove(source.profileId)
                                }
                            }
                        }
                    }
                }

                if (plan.targetKeys.isNotEmpty()) {
                    val grouped = catalog.entries.filter { it.key in plan.targetKeys }.groupBy { it.connectionHash }
                    val outbounds = grouped.values.map { group ->
                        val first = group.first()
                        ProbeOutboundSpec(first.outboundTag, first.node)
                    }
                    val signature = sha256Hex(outbounds.joinToString("|") { it.tag + ":" + it.node.type + ":" + it.node.server + ":" + it.node.port } +
                        "#" + sha256Hex(outbounds.joinToString(";") { nodeParamHash(it.node) }))

                    val configured: Boolean = try {
                        withTimeoutOrNull(CONFIGURE_TIMEOUT_MS) {
                            lifecycleMutex.withLock {
                                session.reset()
                                session.configure(outbounds, signature)
                                true
                            }
                        } ?: false
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        false
                    }

                    if (!configured) {
                        synchronized(lock) {
                            if (epoch == runEpoch) {
                                val map = _ui.value.results.toMutableMap()
                                for (key in plan.targetKeys) {
                                    if (map[key] is SpeedState.Testing) map[key] = SpeedState.Failed
                                    keyTokens.remove(key)
                                }
                                _ui.value = _ui.value.copy(results = map, probeError = "独立探测内核启动失败，可重试")
                            }
                        }
                    } else {
                        val jobs = grouped.values.map { group ->
                            async(ioDispatcher) {
                                semaphore.withPermit {
                                    if (!isRunCurrent(runEpoch)) return@withPermit
                                    val delayMs = try {
                                        probe.testNode(group.first().outboundTag, NodeProbe.SPEED_TARGETS, perAttemptTimeoutMs)
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (_: Throwable) {
                                        null
                                    }
                                    synchronized(lock) {
                                        if (epoch == runEpoch && _ui.value.running) {
                                            val map = _ui.value.results.toMutableMap()
                                            val state: SpeedState = if (delayMs != null && delayMs > 0) {
                                                SpeedState.Success(delayMs, clock())
                                            } else {
                                                SpeedState.Failed
                                            }
                                            for (entry in group) {
                                                if (entry.key !in plan.targetKeys || keyTokens[entry.key] != myRunId) continue
                                                if (entry.key !in _ui.value.catalog.entryKeys) continue
                                                map[entry.key] = state
                                                keyTokens.remove(entry.key)
                                            }
                                            _ui.value = _ui.value.copy(results = map)
                                        }
                                    }
                                }
                            }
                        }
                        jobs.forEach { it.await() }
                    }
                }
                addressJobs.forEach { it.join() }
            }
            finishedNormally = true
        } finally {
            var shouldRelease = false
            synchronized(lock) {
                if (epoch == runEpoch && activeRunId == myRunId) {
                    val map = _ui.value.results.toMutableMap()
                    map.forEach { (k, v) -> if (v is SpeedState.Testing && keyTokens[k] == myRunId) map[k] = SpeedState.Cancelled }
                    keyTokens.entries.removeAll { it.value == myRunId }
                    _ui.value = _ui.value.copy(
                        results = map,
                        running = false,
                        lastRunCancelled = _ui.value.lastRunCancelled || !finishedNormally,
                        lastFinishedAtMs = if (finishedNormally) clock() else _ui.value.lastFinishedAtMs,
                    )
                    shouldRelease = true
                } else if (!runningLocked() && startingRunId == null) {
                    // Cancelled/superseded runs also clean up once lifecycleMutex is free; new runs
                    // re-configure under lifecycleMutex, so ordering cannot clobber a newer session.
                    shouldRelease = true
                }
            }
            if (shouldRelease) {
                withContext(NonCancellable) {
                    lifecycleMutex.withLock {
                        withTimeoutOrNull(SESSION_RELEASE_TIMEOUT_MS) { runCatching { session.release() } }
                    }
                }
            }
        }
    }

    private class RunPlan(val targetKeys: Set<ProbeNodeKey>, val addressSources: List<ProbeSourceGroup>)

    private fun isRunCurrent(runEpoch: Long): Boolean = synchronized(lock) { epoch == runEpoch }

    private fun sanitizeAddressReason(raw: String): String {
        val cleaned = Redactor.sanitize(raw).replace(Regex("(?i)https?://\\S*"), "订阅地址").trim()
        return cleaned.ifBlank { "地址不可达" }.take(80)
    }

    private fun releaseSessionInBackground() {
        scope.launch(ioDispatcher) {
            lifecycleMutex.withLock {
                withTimeoutOrNull(SESSION_RELEASE_TIMEOUT_MS) { runCatching { session.release() } }
            }
        }
    }

    companion object {
        private const val ProbeSlotLimit = 4
        private const val ADDRESS_CHECK_TIMEOUT_MS = 8_000L
        private const val CONFIGURE_TIMEOUT_MS = 30_000L
        private const val SESSION_RELEASE_TIMEOUT_MS = 8_000L
        private const val CATALOG_DEBOUNCE_MS = 200L
    }
}
