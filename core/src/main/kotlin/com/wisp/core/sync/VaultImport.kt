package com.wisp.core.sync

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Subscription fetches may outlive the session that committed the policy revision. */
suspend fun <S> importVaultProfiles(
    profiles: List<VaultProfileEntry>,
    state: StateFlow<S>,
    isCurrent: (S) -> Boolean,
    handler: suspend (List<VaultProfileEntry>) -> Int,
): Int = coroutineScope {
    check(isCurrent(state.value))
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        state.first { !isCurrent(it) }
        error("Vault session changed during import")
    }
    try {
        currentCoroutineContext().ensureActive()
        val count = handler(profiles.filterNot { it.deleted })
        check(isCurrent(state.value))
        count
    } finally {
        watcher.cancel()
    }
}
