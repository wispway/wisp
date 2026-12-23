package com.wisp.app.data

import com.wisp.app.corebridge.CoreGroupItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

sealed interface SpeedState {
    data object Untested : SpeedState
    data object Testing : SpeedState
    data class Success(val delayMs: Int, val atMs: Long) : SpeedState
    data object Failed : SpeedState
}

/**
 * Node latency tests through the running kernel (CONTRACT §5). At most 4 concurrent tests,
 * 5 s per node, results are correlated by kernel URLTest history timestamp and never reused
 * across sessions or failed/timeout tests.
 */
class SpeedTester(
    private val scope: CoroutineScope,
    private val timeoutMs: Long = 5_000L,
    private val trigger: suspend (String) -> Unit,
) {
    private val _results = MutableStateFlow<Map<String, SpeedState>>(emptyMap())
    val results: StateFlow<Map<String, SpeedState>> = _results.asStateFlow()

    private val lock = Any()
    private var items: List<CoreGroupItem> = emptyList()
    private var epoch = 0L
    private val waiters = mutableListOf<Waiter>()
    private val testing = mutableSetOf<String>()
    private val jobs = mutableListOf<Job>()
    private val semaphore = Semaphore(4)

    private class Waiter(
        val tag: String,
        val baselineTime: Long,
        val baselineDelay: Int,
        val startSec: Long,
        val deferred: CompletableDeferred<Int>,
    )

    fun beginSession() {
        val oldJobs: List<Job>
        synchronized(lock) {
            epoch++
            waiters.forEach { it.deferred.complete(-1) }
            waiters.clear()
            items = emptyList()
            testing.clear()
            oldJobs = jobs.toList()
            jobs.clear()
            _results.value = emptyMap()
        }
        oldJobs.forEach { it.cancel() }
    }

    fun endSession() = beginSession()

    fun onOutbounds(newItems: List<CoreGroupItem>) {
        synchronized(lock) {
            items = newItems
            val iterator = waiters.iterator()
            while (iterator.hasNext()) {
                val waiter = iterator.next()
                val item = newItems.firstOrNull { it.tag == waiter.tag } ?: continue
                if (item.urlTestDelay <= 0) continue
                val newer = item.urlTestTime > waiter.baselineTime && item.urlTestTime >= waiter.startSec
                val sameSecondChanged = item.urlTestTime == waiter.baselineTime &&
                    item.urlTestTime >= waiter.startSec && item.urlTestDelay != waiter.baselineDelay
                if (newer || sameSecondChanged) {
                    waiter.deferred.complete(item.urlTestDelay)
                    iterator.remove()
                }
            }
        }
    }

    fun testNodes(nodeIds: List<String>) {
        val unique = nodeIds.distinct()
        for (tag in unique) {
            startOne(tag)
        }
    }

    private fun startOne(tag: String) {
        val job: Job
        synchronized(lock) {
            if (!testing.add(tag)) return
            val currentEpoch = epoch
            setResultLocked(tag, SpeedState.Testing, currentEpoch)
            job = scope.launch(Dispatchers.IO) {
                semaphore.withPermit {
                    // A queued node can receive automatic measurements while other nodes run.
                    val waiter = synchronized(lock) {
                        if (currentEpoch != epoch) return@withPermit
                        val old = items.firstOrNull { it.tag == tag }
                        Waiter(tag, old?.urlTestTime ?: -1L, old?.urlTestDelay ?: -1,
                            System.currentTimeMillis() / 1000, CompletableDeferred()).also { waiters += it }
                    }
                    val delay = runCatching {
                        withTimeoutOrNull(timeoutMs) {
                            trigger(tag)
                            waiter.deferred.await()
                        }
                    }.getOrNull()
                    synchronized(lock) {
                        if (currentEpoch == epoch) {
                            waiters.remove(waiter)
                            testing.remove(tag)
                            val state = if (delay != null && delay > 0) {
                                SpeedState.Success(delay, System.currentTimeMillis())
                            } else SpeedState.Failed
                            setResultLocked(tag, state, currentEpoch)
                        }
                    }
                }
            }
            jobs += job
            if (jobs.size > 64) jobs.removeAll { it.isCompleted }
        }
    }

    private fun setResultLocked(tag: String, state: SpeedState, forEpoch: Long) {
        if (forEpoch != epoch) return
        val map = _results.value.toMutableMap()
        map[tag] = state
        _results.value = map
    }
}
