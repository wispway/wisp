package com.wisp.core.sync

import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.receiveAsFlow

/** Bind edits to the session at commit time. Debounce pending work, never cancel a running push. */
class PolicyAutoSync<S>(
    private val current: () -> S,
    private val enabledEpoch: (S) -> Long?,
) {
    private val edits = Channel<Long>(Channel.CONFLATED)

    fun onLocalEdit() {
        enabledEpoch(current())?.let { edits.trySend(it) }
    }

    @OptIn(FlowPreview::class)
    suspend fun collect(delayMs: Long, sync: suspend (S) -> Unit) {
        edits.receiveAsFlow().debounce(delayMs).collect { epoch ->
            val state = current()
            if (enabledEpoch(state) == epoch) sync(state)
        }
    }
}
