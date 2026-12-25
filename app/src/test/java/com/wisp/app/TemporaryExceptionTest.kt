package com.wisp.app

import com.wisp.app.data.PolicyStore
import com.wisp.app.data.TemporaryRuleStore
import com.wisp.app.service.temporary.TemporaryRuleCoordinator
import com.wisp.core.model.Targets
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.TemporaryException
import com.wisp.core.policy.TemporaryRules
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TemporaryExceptionTest {
    private class TempDir {
        val dir = kotlin.io.path.createTempDirectory("wisp-temp-test").toFile()
        fun cleanup() = dir.deleteRecursively()
    }

    private class FakeHost(
        var ctx: TemporaryRuleCoordinator.ActiveContext? = TemporaryRuleCoordinator.ActiveContext(7L, "tok1", "prof1", true),
        var mode: String = "ok", // ok | no_commit_fail | fail_after_commit
    ) : TemporaryRuleCoordinator.Host {
        var beforeCommit: suspend () -> Unit = {}
        val calls = mutableListOf<List<TemporaryException>>()
        val policies = mutableListOf<ProfilePolicy>()
        val logs = mutableListOf<String>()

        override fun activeContext(): TemporaryRuleCoordinator.ActiveContext? = ctx

        override suspend fun applyCandidate(
            epoch: Long,
            profileId: String,
            candidateTemp: List<TemporaryException>,
            candidatePolicy: ProfilePolicy,
            commit: suspend () -> Unit,
        ): Boolean {
            calls.add(candidateTemp)
            policies.add(candidatePolicy)
            if (mode == "no_commit_fail") return false
            beforeCommit()
            commit()
            if (mode == "fail_after_commit") return false
            return true
        }

        override fun log(message: String, isWarning: Boolean) {
            logs.add(message)
        }
    }

    private fun store(dir: File, now: () -> Long) = TemporaryRuleStore(dir, now)

    @Test fun sessionScopeSurvivesReloadAndTokenChangeEndsItAndRestartDropsIt() = runBlocking {
        val td = TempDir()
        try {
            var now = 10_000L
            val s1 = store(td.dir, { now })
            s1.initialize()
            s1.beginVpnSession("tok1")
            val sessItem = TemporaryRules.create("te_a", "prof1", "a.example.com", Targets.DIRECT, now, null, "tok1")!!
            val timed = TemporaryRules.create("te_b", "prof1", "b.example.com", Targets.DIRECT, now, now + 120_000L, "tok1")!!
            assertTrue(s1.upsert(sessItem))
            assertTrue(s1.upsert(timed))
            assertEquals(2, s1.activeFor("prof1").size)
            // Cross-profile isolation: other profile never sees these rules even with same token.
            assertEquals(0, s1.activeFor("prof2").size)
            // Internal reload keeps same session token -> session rule remains.
            assertEquals(2, s1.activeFor("prof1").size)
            // Simulated process restart: initialize drops session-scoped leftovers, keeps timed.
            val s2 = store(td.dir, { now })
            s2.initialize()
            assertEquals(1, s2.activeFor("prof1").size)
            // New VPN session token also excludes old session items even if still on disk.
            val s3 = store(td.dir, { now })
            s3.initialize()
            s3.upsert(sessItem)
            s3.beginVpnSession("tok2")
            assertTrue(s3.activeFor("prof1").none { it.id == "te_a" })
            // Manual disconnect cleanup removes session rules immediately, keeps timed.
            s3.beginVpnSession("tok1")
            s3.endSessionCleanup()
            assertEquals("", s3.currentSessionToken())
            assertEquals(listOf("te_b"), s3.items.value.map { it.id })
        } finally {
            td.cleanup()
        }
    }

    @Test fun timedExpiryIsAbsoluteAcrossRestartAndNeverExtended() = runBlocking {
        val td = TempDir()
        try {
            var now = 100_000L
            val s1 = store(td.dir, { now })
            s1.initialize()
            val item = TemporaryRules.create("te_t", "prof1", "t.example.com", PolicyTargets.PROXY, now, now + 60_000L, "s1")!!
            s1.upsert(item)
            // Restart after 30s: still active with the exact same expiresAtMs.
            now += 30_000L
            val s2 = store(td.dir, { now })
            s2.initialize()
            val reloaded = s2.items.value.single()
            assertEquals(160_000L, reloaded.expiresAtMs)
            assertEquals(1, s2.activeFor("prof1").size)
            // Reach exact expiry timestamp: expired at now >= expiresAtMs.
            now = 160_000L
            val s3 = store(td.dir, { now })
            s3.initialize()
            assertEquals(0, s3.items.value.size)
        } finally {
            td.cleanup()
        }
    }

    @Test fun coordinatorEnforcesRuleModeAndRollsBackStoreWhenApplyFails() = runBlocking {
        val td = TempDir()
        try {
            var now = 5_000L
            val ts = store(td.dir, { now })
            ts.initialize()
            ts.beginVpnSession("tok1")
            val ps = PolicyStore(td.dir)
            ps.initialize()
            ps.upsertPersonalRule("prof1", PersonalRule("pr_old", "DOMAIN", "keep.com", Targets.DIRECT))
            val host = FakeHost(ctx = null)
            val coord = TemporaryRuleCoordinator(ts, ps, host) { now }

            val rDisconnected = coord.create("prof1", "x.example.com", Targets.DIRECT, null)
            assertFalse(rDisconnected.ok)
            assertEquals(0, host.calls.size)
            assertEquals(0, ts.items.value.size)

            host.ctx = TemporaryRuleCoordinator.ActiveContext(7L, "tok1", "prof1", false)
            assertFalse(coord.create("prof1", "x.example.com", Targets.DIRECT, null).ok)
            assertEquals(0, ts.items.value.size)

            // Fake-IP rejected before hitting host reload
            host.ctx = TemporaryRuleCoordinator.ActiveContext(7L, "tok1", "prof1", true)
            assertFalse(coord.create("prof1", "198.18.1.5", Targets.DIRECT, null).ok)
            assertEquals(0, host.calls.size)

            // Host fails without committing: store untouched.
            host.mode = "no_commit_fail"
            assertFalse(coord.create("prof1", "x.example.com", Targets.DIRECT, null).ok)
            assertEquals(0, ts.items.value.size)

            // Host commits to disk and THEN fails (rollback path): snapshot restore brings store back.
            host.mode = "fail_after_commit"
            val beforeTemp = ts.items.value
            val beforePersonal = ps.policyFor("prof1").personalRules
            assertFalse(coord.create("prof1", "x.example.com", Targets.DIRECT, 60_000L).ok)
            assertEquals(beforeTemp, ts.items.value)
            assertEquals(beforePersonal, ps.policyFor("prof1").personalRules)

            // Successful create replaces same exact target (direct -> proxy) rather than duplicating.
            host.mode = "ok"
            run { val r = coord.create("prof1", "x.example.com", Targets.DIRECT, null); assertTrue(r.message, r.ok) }
            assertTrue(coord.create("prof1", "x.example.com", PolicyTargets.PROXY, 60_000L).ok)
            assertEquals(1, ts.items.value.size)
            assertEquals(PolicyTargets.PROXY, ts.items.value.single().target)
        } finally {
            td.cleanup()
        }
    }

    @Test fun revokeAndConvertToPermanentSyncKernelAndStoreAndRespectPort() = runBlocking {
        val td = TempDir()
        try {
            var now = 20_000L
            val ts = store(td.dir, { now })
            ts.initialize()
            ts.beginVpnSession("tok1")
            val ps = PolicyStore(td.dir)
            ps.initialize()
            val host = FakeHost()
            val coord = TemporaryRuleCoordinator(ts, ps, host) { now }

            assertTrue(coord.create("prof1", "c.example.com", Targets.DIRECT, null).ok)
            val id1 = ts.items.value.single().id
            assertTrue(coord.revoke(id1).ok)
            assertTrue(ts.items.value.isEmpty())
            assertEquals(2, host.calls.size) // create + revoke
            assertTrue(host.calls.last().isEmpty())

            // Convert to permanent in live rule mode: atomic candidate without temp + with personal
            assertTrue(coord.create("prof1", "d.example.com", Targets.REJECT, null).ok)
            val id2 = ts.items.value.single().id
            assertTrue(coord.convertToPermanent(id2).ok)
            assertTrue(ts.items.value.isEmpty())
            val personal = ps.policyFor("prof1").personalRules.single()
            assertEquals("d.example.com", personal.value)
            assertEquals(Targets.REJECT, personal.target)
            assertTrue(personal.enabled)
            assertEquals("个人规则应与内核候选同时包含转永久项", 1, host.policies.last().personalRules.size)

            // Port-restricted item cannot be widened on convert-to-permanent
            val portItem = TemporaryRules.create("te_p", "prof1", "e.example.com", Targets.DIRECT, now, null, "tok1", port = 8443)!!
            ts.upsert(portItem)
            assertFalse(coord.convertToPermanent("te_p").ok)
            assertEquals(1, ts.items.value.count { it.id == "te_p" })
        } finally {
            td.cleanup()
        }
    }

    @Test fun expiryTickReloadsCurrentProfileAndCleansOtherProfilesWithoutReload() = runBlocking {
        val td = TempDir()
        try {
            var now = 1_000L
            val ts = store(td.dir, { now })
            ts.initialize()
            ts.beginVpnSession("tok1")
            val ps = PolicyStore(td.dir)
            ps.initialize()
            val host = FakeHost()
            val coord = TemporaryRuleCoordinator(ts, ps, host) { now }

            ts.upsert(TemporaryRules.create("exp_cur", "prof1", "cur.example.com", Targets.DIRECT, now, now + 1_000L, "tok1")!!)
            ts.upsert(TemporaryRules.create("sess_cur", "prof1", "sess.example.com", Targets.DIRECT, now, null, "tok1")!!)
            ts.upsert(TemporaryRules.create("exp_other", "prof2", "oth.example.com", Targets.DIRECT, now, now + 1_000L, "tok1")!!)
            assertEquals(0, coord.pruneExpiredNow())

            // Simulate controlled clock advancing past expiry while VPN session continues.
            now += 1_000L
            assertEquals(2, coord.pruneExpiredNow())
            assertEquals(1, host.calls.size) // only current profile's kernel was reloaded once
            assertTrue(host.calls.single().none { it.id == "exp_cur" })
            assertTrue(host.calls.single().any { it.id == "sess_cur" }) // session rule survives expiry of timed rule
            assertEquals(listOf("sess_cur"), ts.items.value.map { it.id })
        } finally {
            td.cleanup()
        }
    }

    @Test fun expiryFailureKeepsCurrentItemForRetryAndProfileIsolationHolds() = runBlocking {
        val td = TempDir()
        try {
            var now = 1_000L
            val ts = store(td.dir, { now })
            ts.initialize()
            ts.beginVpnSession("tok1")
            val ps = PolicyStore(td.dir)
            ps.initialize()
            val host = FakeHost(mode = "fail_after_commit")
            val coord = TemporaryRuleCoordinator(ts, ps, host) { now }

            ts.upsert(TemporaryRules.create("exp_cur", "prof1", "cur.example.com", Targets.DIRECT, now, now + 500L, "tok1")!!)
            now = 2_000L
            assertEquals(0, coord.pruneExpiredNow())
            // Expired item is rolled back into store for a later retry (and never reported active).
            assertTrue(ts.items.value.any { it.id == "exp_cur" })
            assertEquals(0, ts.activeFor("prof1", now).size)
        } finally {
            td.cleanup()
        }
    }

    @Test fun revokeDuringExpiryWindowStillRemovesLiveRoute() = runBlocking {
        val td = TempDir()
        try {
            var now = 1_000L
            val ts = store(td.dir) { now }
            ts.initialize(); ts.beginVpnSession("tok1")
            val ps = PolicyStore(td.dir); ps.initialize()
            val host = FakeHost()
            val coord = TemporaryRuleCoordinator(ts, ps, host) { now }
            assertTrue(coord.create("prof1", "expired.example", Targets.DIRECT, 500L).ok)
            val item = ts.items.value.single()
            now += 501L
            assertFalse(coord.convertToPermanent(item.id).ok)
            assertTrue(coord.revoke(item.id).ok)
            assertTrue(host.calls.last().isEmpty())
            assertTrue(ps.policyFor("prof1").personalRules.isEmpty())
        } finally { td.cleanup() }
    }

    @Test fun expiryAndCreateCannotApplySnapshotsOutOfOrder() = runBlocking {
        val td = TempDir()
        try {
            var now = 1_000L
            val ts = store(td.dir) { now }
            ts.initialize(); ts.beginVpnSession("tok1")
            val ps = PolicyStore(td.dir); ps.initialize()
            val host = FakeHost()
            val coord = TemporaryRuleCoordinator(ts, ps, host) { now }
            assertTrue(coord.create("prof1", "expire.example", Targets.REJECT, 500L).ok)
            val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
            val resume = kotlinx.coroutines.CompletableDeferred<Unit>()
            host.beforeCommit = { entered.complete(Unit); resume.await() }
            val pending = async { coord.create("prof1", "new.example", Targets.DIRECT, null) }
            entered.await()
            now += 501
            val tick = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { coord.pruneExpiredNow() }
            resume.complete(Unit)
            assertTrue(pending.await().ok); tick.await()
            assertEquals(listOf("new.example"), host.calls.last().map { it.value })
        } finally { td.cleanup() }
    }

    @Test fun delayedDisconnectCleanupDoesNotInvalidateANewSession() = runBlocking {
        val td = TempDir()
        try {
            val ts = store(td.dir) { 100L }; ts.initialize()
            ts.beginVpnSession("old")
            val ended = ts.invalidateSessionNow()
            ts.beginVpnSession("new")
            ts.upsert(TemporaryRules.create("te_new", "prof1", "new.example", Targets.DIRECT, 100L, null, "new")!!)
            ts.endSessionCleanup(ended)
            assertEquals("new", ts.currentSessionToken())
            assertEquals(1, ts.activeFor("prof1").size)
        } finally { td.cleanup() }
    }

    @Test fun conversionRetainsPriorityOverAnEarlierBlockRule() = runBlocking {
        val td = TempDir()
        try {
            val ts = store(td.dir) { 100L }; ts.initialize(); ts.beginVpnSession("tok1")
            val ps = PolicyStore(td.dir); ps.initialize()
            ps.upsertPersonalRule("prof1", PersonalRule("old", "DOMAIN", "test.example", Targets.REJECT))
            val host = FakeHost()
            val coord = TemporaryRuleCoordinator(ts, ps, host) { 100L }
            assertTrue(coord.create("prof1", "test.example", Targets.DIRECT, null).ok)
            assertTrue(coord.convertToPermanent(ts.items.value.single().id).ok)
            assertEquals(listOf(Targets.DIRECT, Targets.REJECT), ps.policyFor("prof1").personalRules.map { it.target })
            assertEquals(host.policies.last(), ps.policyFor("prof1"))
        } finally { td.cleanup() }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun firstDeadlineWakesIdleWorkerAndAnEarlierOnePreemptsIt() = kotlinx.coroutines.test.runTest {
        val td = TempDir()
        try {
            fun now() = 1_000L + testScheduler.currentTime
            val ts = store(td.dir, ::now)
            ts.initialize(); ts.beginVpnSession("tok1")
            val ps = PolicyStore(td.dir); ps.initialize()
            val host = FakeHost()
            val coord = TemporaryRuleCoordinator(ts, ps, host, ::now)
            coord.start(backgroundScope)
            testScheduler.runCurrent()
            // Keep virtual time frozen while the store commits on a real IO dispatcher.
            runBlocking { assertTrue(coord.create("prof1", "long.example", Targets.DIRECT, 60_000L).ok) }
            testScheduler.runCurrent()
            runBlocking { assertTrue(coord.create("prof1", "short.example", Targets.DIRECT, 300L).ok) }
            val shortId = ts.items.value.single { it.value == "short.example" }.id
            testScheduler.advanceTimeBy(299L)
            assertEquals(2, host.calls.size)
            testScheduler.advanceTimeBy(1L)
            testScheduler.runCurrent()
            assertEquals("long.example", host.calls.last().single().value)
            // Wait for any IO in the expiry transaction to finish before removing the fixture.
            assertFalse(coord.convertToPermanent(shortId).ok)
            assertEquals("long.example", ts.items.value.single().value)
        } finally { td.cleanup() }
    }

    @Test fun appPolicyReplacementAndConversionRollbackKeepExactlyOneRule() = runBlocking {
        val td = TempDir()
        try {
            val ts = store(td.dir) { 20_000L }
            ts.initialize()
            ts.beginVpnSession("tok1")
            val ps = PolicyStore(td.dir)
            ps.initialize()
            val host = FakeHost()
            val coord = TemporaryRuleCoordinator(ts, ps, host) { 20_000L }
            val pkg = "com.example.demo"
            assertTrue(coord.createForApp("prof1", pkg, Targets.DIRECT, null).ok)
            assertTrue(coord.createForApp("prof1", pkg, PolicyTargets.PROXY, 900_000L).ok)
            val rule = ts.items.value.single()
            assertEquals(PolicyTargets.PROXY, rule.target)
            host.mode = "fail_after_commit"
            assertFalse(coord.convertToPermanent(rule.id).ok)
            assertEquals(rule, ts.items.value.single())
            assertNull(ps.policyFor("prof1").appPolicies[pkg])
            host.mode = "ok"
            assertTrue(coord.convertToPermanent(rule.id).ok)
            assertTrue(ts.items.value.isEmpty() && host.calls.last().isEmpty())
            assertEquals(PolicyTargets.PROXY, ps.policyFor("prof1").appPolicies[pkg])
            assertEquals(ps.policyFor("prof1"), host.policies.last())
        } finally {
            td.cleanup()
        }
    }
}
