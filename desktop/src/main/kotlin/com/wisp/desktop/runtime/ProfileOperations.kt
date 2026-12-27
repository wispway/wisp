package com.wisp.desktop.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** An import and its reload outlive the dialog. Reopening it must not admit a competing edit. */
internal class ProfileOperations(private val scope: CoroutineScope) {
    private val current = MutableStateFlow<String?>(null)
    val progress = current.asStateFlow()

    // Scheduled refresh and cloud restore must neither race an edit nor silently skip a busy slot.
    suspend fun <T> whenIdle(block: suspend () -> T): T {
        while (!current.compareAndSet(null, "处理中…")) current.first { it == null }
        return try {
            block()
        } finally {
            current.value = null
        }
    }

    suspend fun <T> submitWhenIdle(block: suspend (report: (String) -> Unit) -> T): Deferred<T> {
        while (true) {
            submit(block)?.let { return it }
            current.first { it == null }
        }
    }

    fun <T> submit(block: suspend (report: (String) -> Unit) -> T): Deferred<T>? {
        if (!current.compareAndSet(null, "处理中…")) return null
        return scope.async { block { current.value = it } }.also { job ->
            job.invokeOnCompletion { current.value = null }
        }
    }
}
