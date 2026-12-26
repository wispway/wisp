package com.wisp.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class HeroEgressState(
    val key: String? = null,
    val loading: Boolean = false,
    val info: EgressInfo? = null,
)

/**
 * Lightweight session-scoped on-demand cache for Dashboard Hero exit IP/region display (v2.1.0).
 * Queries at most once per `(profileId, startedAtMs, nodeId)` when live; zero background polling.
 */
class HeroEgressCache internal constructor(
    private val fetcher: suspend (nodeId: String, url: String) -> ProbeOutcome,
) {
    constructor(nodeProbe: NodeProbe) : this({ nid, url ->
        nodeProbe.fetch(
            nid,
            url,
            timeoutMs = 5_000L,
            maxBodyBytes = 8192,
            headers = mapOf("Accept" to "application/json"),
        )
    })

    private val mutex = Mutex()
    private val _state = MutableStateFlow(HeroEgressState())
    val state: StateFlow<HeroEgressState> = _state.asStateFlow()

    fun clear() {
        if (_state.value.key != null || _state.value.info != null || _state.value.loading) {
            _state.value = HeroEgressState()
        }
    }

    suspend fun ensureLoaded(key: String, nodeId: String) {
        val current = _state.value
        if (current.key == key && (current.info != null || current.loading)) return
        mutex.withLock {
            val latest = _state.value
            if (latest.key == key && (latest.info != null || latest.loading)) return
            _state.value = HeroEgressState(key = key, loading = true, info = null)
        }
        val result = try {
            EgressChecker.lookup(nodeId, fetcher)
        } catch (e: CancellationException) {
            if (_state.value.key == key && _state.value.loading) {
                _state.value = HeroEgressState(key = null, loading = false, info = null)
            }
            throw e
        } catch (_: Throwable) {
            EgressLookupResult.Error("查询失败")
        }
        if (_state.value.key == key) {
            val info = (result as? EgressLookupResult.Ok)?.info
            _state.value = HeroEgressState(key = key, loading = false, info = info)
        }
    }
}
