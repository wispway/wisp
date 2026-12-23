package com.wisp.app.service

import kotlinx.coroutines.CancellationException

internal sealed interface ReloadOutcome {
    data object Success : ReloadOutcome
    data class FailedRestored(val reason: String) : ReloadOutcome
    data class FailedUnrecoverable(val newReason: String, val restoreReason: String) : ReloadOutcome
}

/** The caller serializes transitions. A stop or revocation always wins over rollback. */
internal suspend fun reloadTransaction(
    current: () -> Boolean,
    verify: suspend () -> Unit,
    activate: suspend () -> Unit,
    commit: suspend () -> Unit,
    restore: suspend (restart: Boolean) -> Unit,
): ReloadOutcome {
    fun checkSession() {
        if (!current()) throw CancellationException("连接已结束")
    }
    var touchedService = false
    checkSession()
    try {
        verify()
        checkSession()
        touchedService = true
        activate()
        checkSession()
        commit()
        checkSession()
        return ReloadOutcome.Success
    } catch (e: Exception) {
        checkSession()
        val reason = e.message ?: e.javaClass.simpleName
        return try {
            restore(touchedService)
            checkSession()
            ReloadOutcome.FailedRestored(reason)
        } catch (rollback: Exception) {
            checkSession()
            ReloadOutcome.FailedUnrecoverable(reason, rollback.message ?: rollback.javaClass.simpleName)
        }
    }
}
