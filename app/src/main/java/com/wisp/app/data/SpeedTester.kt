package com.wisp.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

sealed interface SpeedState {
    data object Untested : SpeedState
    data object Testing : SpeedState
    data class Success(val delayMs: Int, val atMs: Long) : SpeedState
    data object Failed : SpeedState
    data object Cancelled : SpeedState
}

/**
 * Manual latency tests shared by home, the node list and "test all" (CONTRACT §10 A).
 * Every test sends a real HTTP request through the tested node via the kernel probe slot;
 * targets are tried in a fixed order and only the first valid response counts. At most 4
 * tests run at once, stale results from a previous session are discarded and the user's
 * manual selection is never touched.
 */
class SpeedTester(
    private val scope: CoroutineScope,
    private val probe: NodeProbeClient,
    private val targets: List<TestTarget> = NodeProbe.SPEED_TARGETS,
    private val perAttemptTimeoutMs: Long = 5_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _results = MutableStateFlow<Map<String, SpeedState>>(emptyMap())
    val results: StateFlow<Map<String, SpeedState>> = _results.asStateFlow()

    private val lock = Any()
    private var epoch = 0L
    private val jobs = mutableListOf<Job>()
    private val testing = mutableSetOf<String>()
    private val semaphore = Semaphore(MAX_CONCURRENCY)

    fun beginSession() {
        val oldJobs: List<Job>
        synchronized(lock) {
            epoch++
            testing.clear()
            oldJobs = jobs.toList()
            jobs.clear()
            _results.value = emptyMap()
        }
        oldJobs.forEach { it.cancel() }
    }

    fun endSession() = beginSession()

    fun testNodes(nodeIds: List<String>) {
        for (tag in nodeIds.distinct()) startOne(tag)
    }

    /** Testing state for a node without starting a duplicate test. */
    private fun startOne(tag: String) {
        val currentEpoch: Long
        synchronized(lock) {
            if (!testing.add(tag)) return
            currentEpoch = epoch
            setResultLocked(tag, SpeedState.Testing, currentEpoch)
        }
        val job = scope.launch(Dispatchers.IO) {
            try {
                val delay = semaphore.withPermit {
                    if (!isCurrent(currentEpoch)) return@withPermit null
                    probe.testNode(tag, targets, perAttemptTimeoutMs)
                }
                synchronized(lock) {
                    if (currentEpoch != epoch) return@synchronized
                    testing.remove(tag)
                    val state = if (delay != null && delay > 0) SpeedState.Success(delay, clock()) else SpeedState.Failed
                    setResultLocked(tag, state, currentEpoch)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                synchronized(lock) {
                    if (currentEpoch == epoch) {
                        testing.remove(tag)
                        setResultLocked(tag, SpeedState.Failed, currentEpoch)
                    }
                }
            }
        }
        synchronized(lock) {
            jobs += job
            if (jobs.size > 64) jobs.removeAll { it.isCompleted }
        }
    }

    private fun isCurrent(forEpoch: Long): Boolean = synchronized(lock) { forEpoch == epoch }

    private fun setResultLocked(tag: String, state: SpeedState, forEpoch: Long) {
        if (forEpoch != epoch) return
        val map = _results.value.toMutableMap()
        map[tag] = state
        _results.value = map
    }

    companion object {
        const val MAX_CONCURRENCY = 4
    }
}
