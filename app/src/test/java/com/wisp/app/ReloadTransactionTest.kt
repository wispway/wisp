package com.wisp.app

import com.wisp.app.service.ReloadOutcome
import com.wisp.app.service.reloadTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ReloadTransactionTest {
    private val events = mutableListOf<String>()
    private fun run(failAt: String, rollbackFails: Boolean = false, revokedAt: String? = null): ReloadOutcome = runBlocking {
        var live = true
        fun step(name: String) {
            events += name
            if (name == revokedAt) live = false
            if (name == failAt) error(name)
        }
        reloadTransaction(
            current = { live },
            verify = { step("verify") },
            activate = { step("activate") },
            commit = { step("commit") },
            restore = { restart ->
                step(if (restart) "restart previous" else "restore files")
                if (rollbackFails) error("rollback")
            },
        )
    }

    @Test fun commitOnlyAfterActivation() {
        assertEquals(ReloadOutcome.Success, run(""))
        assertEquals(listOf("verify", "activate", "commit"), events)
    }

    @Test fun checkFailureDoesNotRestartRunningService() {
        assertEquals(ReloadOutcome.FailedRestored("verify"), run("verify"))
        assertEquals(listOf("verify", "restore files"), events)
    }

    @Test fun badCandidateNeverReplacesIndex() {
        assertEquals(ReloadOutcome.FailedRestored("activate"), run("activate"))
        assertEquals(listOf("verify", "activate", "restart previous"), events)
    }

    @Test fun failedIndexWriteRestoresOldService() {
        assertEquals(ReloadOutcome.FailedRestored("commit"), run("commit"))
        assertEquals(listOf("verify", "activate", "commit", "restart previous"), events)
    }

    @Test fun failedRollbackKeepsBothErrors() {
        assertEquals(ReloadOutcome.FailedUnrecoverable("activate", "rollback"), run("activate", rollbackFails = true))
    }

    @Test fun stopOrRevocationBeatsBothSuccessAndFailure() {
        for (failAt in listOf("", "activate")) {
            events.clear()
            assertThrows(CancellationException::class.java) { run(failAt, revokedAt = "activate") }
            assertEquals(listOf("verify", "activate"), events)
        }
    }
}
