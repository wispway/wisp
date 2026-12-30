package com.wisp.desktop

import com.wisp.core.sync.PolicyAutoSync
import com.wisp.core.sync.VaultPayload
import com.wisp.core.sync.VaultProfileEntry
import com.wisp.core.sync.WispOfflineBackupCrypto
import com.wisp.core.sync.WispOfflineSnapshot
import com.wisp.core.parse.SubscriptionQuota
import com.wisp.desktop.data.TrafficRankEntry
import com.wisp.desktop.runtime.WindowsPrivilege
import com.wisp.desktop.runtime.withoutConnectionHistory
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.policy.PersonalRule
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettingsStore
import com.wisp.desktop.data.EnginePhase
import com.wisp.desktop.data.TrafficSample
import com.wisp.desktop.runtime.DesktopEngineController
import com.wisp.desktop.runtime.SingBoxProcessManager
import com.wisp.desktop.runtime.SystemProxySnapshot
import com.wisp.desktop.runtime.WindowsSystemProxy
import com.wisp.desktop.runtime.runNodeTests
import com.wisp.desktop.runtime.runPowerShell
import kotlinx.coroutines.flow.MutableStateFlow
import com.wisp.desktop.runtime.withTrafficSample
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DesktopRuntimeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val paths get() = DesktopPaths(tmp.root)
    private val original = SystemProxySnapshot(0, "旧代理:8080", null)
    private val encoded = Json.encodeToString(SystemProxySnapshot.serializer(), original)

    // transition dispatches to real IO; its continuation may be queued after the
    // first runCurrent returns. Keep pumping without advancing virtual time.
    private suspend fun TestCoroutineScheduler.drainUntilComplete(job: Job) = withTimeout(5000) {
        while (!job.isCompleted) {
            runCurrent()
            delay(10)
        }
    }

    @Test fun batchReservesOnlyIdleNodesAndCannotClearANewerRetest() = kotlinx.coroutines.test.runTest {
        val state = MutableStateFlow(DesktopRuntimeState(phase = EnginePhase.RUNNING))
        val singles = CompletableDeferred<Int>()
        val slow = CompletableDeferred<Int>()
        fun single(id: String) = launch {
            state.runNodeTests(listOf(id), false, { true }) { singles.await() }
        }
        single("busy")
        val measured = mutableListOf<String>()
        val batch = launch {
            state.runNodeTests(listOf("busy", "fast", "fast", "slow"), true, { true }) {
                measured += it
                if (it == "slow") slow.await() else 10
            }
        }
        testScheduler.runCurrent()
        assertEquals(listOf("fast", "slow"), measured)
        assertEquals(setOf("busy", "slow"), state.value.testingNodeIds)
        assertEquals(0.5f, state.value.testProgress, 0f)
        state.runNodeTests(listOf("slow"), false, { true }) { error("already in batch") }
        state.runNodeTests(listOf("other"), true, { true }) { error("second batch") }
        single("fast")
        testScheduler.runCurrent()
        slow.complete(50)
        batch.join()
        assertFalse(state.value.testingNodes)
        assertEquals(setOf("busy", "fast"), state.value.testingNodeIds)
        singles.complete(20)
        testScheduler.runCurrent()
        assertTrue(state.value.testingNodeIds.isEmpty())
        assertEquals(mapOf("busy" to 20, "fast" to 20, "slow" to 50), state.value.nodeDelays)
    }

    @Test fun cancelledAndReplacedNodeTestsReleaseOnlyTheirOwnReservations() = kotlinx.coroutines.test.runTest {
        val running = DesktopRuntimeState(phase = EnginePhase.RUNNING)
        val state = MutableStateFlow(running)
        val result = CompletableDeferred<Int>()
        var original = true
        val old = launch { state.runNodeTests(listOf("a"), true, { original }) { result.await() } }
        testScheduler.runCurrent()
        assertTrue(state.value.testingNodes)
        original = false
        state.value = running
        val replacement = launch {
            state.runNodeTests(listOf("a", "b"), true, { true }) { kotlinx.coroutines.awaitCancellation() }
        }
        testScheduler.runCurrent()
        result.complete(42)
        old.join()
        assertTrue(state.value.testingNodes)
        assertEquals(setOf("a", "b"), state.value.testingNodeIds)
        assertTrue(state.value.nodeDelays.isEmpty())
        replacement.cancel()
        replacement.join()
        assertEquals(running, state.value)
    }

    @Test fun speedTilesDistinguishWarmupFromMeasuredIdleAndDropDisconnectedRates() {
        val idle = TrafficSample(0L, 0L)
        var state = DesktopRuntimeState(phase = EnginePhase.RUNNING).withTrafficSample(idle)
        assertEquals(listOf(idle), state.trafficHistory)
        for (i in 1L..50L) state = state.withTrafficSample(TrafficSample(i, i * 2))
        assertEquals(42, state.trafficHistory.size)
        assertEquals(TrafficSample(9L, 18L), state.trafficHistory.first())
        assertEquals(50L, state.downBps)
        assertEquals(100L, state.upBps)
        state = state.withTrafficSample(null)
        assertTrue(state.trafficHistory.isEmpty())
        assertEquals(0L, state.downBps)
        assertEquals(0L, state.upBps)
    }

    @Test fun onlyOneInstanceCanRecoverTheSameProxy() {
        val root = tmp.root.toPath()
        checkNotNull(acquireInstance(root)).use { assertNull(acquireInstance(root)) }
        checkNotNull(acquireInstance(root)).close()
    }

    @Test fun elevatedChildWaitsForShutdownToReleaseTheInstance() = runBlocking {
        val root = tmp.root.toPath()
        val lock = checkNotNull(acquireInstance(root))
        val child = launch(Dispatchers.IO) {
            checkNotNull(acquireInstance(root, waitForHandoff = true)).close()
        }
        try {
            delay(200)
            assertTrue(child.isActive)
        } finally {
            lock.close()
        }
        withTimeout(3000) { child.join() }
        assertFalse(WindowsPrivilege.canSetTun(true, elevated = false))
        assertTrue(WindowsPrivilege.canSetTun(false, elevated = false))
        assertTrue(WindowsPrivilege.canSetTun(true, elevated = true))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun autoSyncKeepsInFlightEditsAndDiscardsStaleSessions() = kotlinx.coroutines.test.runTest {
        var epoch: Long? = 1L
        val sync = PolicyAutoSync({ epoch }) { it }
        val calls = mutableListOf<Long?>()
        val release = CompletableDeferred<Unit>()
        backgroundScope.launch { sync.collect(500) { calls += it; release.await() } }
        sync.onLocalEdit()
        testScheduler.advanceTimeBy(300)
        sync.onLocalEdit()
        testScheduler.advanceTimeBy(300)
        assertTrue(calls.isEmpty())
        testScheduler.advanceTimeBy(300)
        sync.onLocalEdit()
        testScheduler.advanceTimeBy(600)
        assertEquals(listOf(1L), calls)
        release.complete(Unit)
        testScheduler.advanceTimeBy(600)
        assertEquals(listOf(1L, 1L), calls)
        sync.onLocalEdit()
        epoch = 2L
        testScheduler.advanceTimeBy(600)
        sync.onLocalEdit()
        epoch = null
        testScheduler.advanceTimeBy(600)
        assertEquals(2, calls.size)
    }

    @Test fun staleQuotaAndRankingsDoNotSurviveRefreshAndClear() = runBlocking {
        val profiles = DesktopProfileStore(paths)
        val raw = "socks://node.example.org:1080#NodeA"
        val url = "https://example.org/feed"
        val first = profiles.importFromText(raw, "Test", url, quota = SubscriptionQuota(expireEpochSec = 123)).getOrThrow()
        assertNotNull(first.meta.quota)
        val refreshed = profiles.importFromText(raw, "Test", url, existingId = first.meta.id).getOrThrow()
        assertNull(refreshed.meta.quota)
        val rank = listOf(TrafficRankEntry("item", 55L, 1))
        val cleared = DesktopRuntimeState(processRanking = rank, hostRanking = rank).withoutConnectionHistory()
        assertTrue(cleared.processRanking.isEmpty() && cleared.hostRanking.isEmpty())
        val cname = com.wisp.desktop.runtime.parseDnsLogLine("dns: exchanged test.org. 300 IN CNAME face.example.org.", 1, 2)
        assertEquals("face.example.org.", cname?.answer)
    }

    @Test fun failedReadOrBackupNeverAppliesAndCorruptBackupSurvives() = runBlocking {
        var reads = 0
        val proxy = WindowsSystemProxy(paths, true) { _, env ->
            assertTrue(env.isEmpty())
            if (++reads == 1) 1 to "" else 0 to encoded
        }
        assertFalse(proxy.enable(7890))
        assertFalse(paths.proxyBackupFile.exists())
        paths.proxyBackupFile.writeText("{}")
        assertFalse(proxy.recoverIfNeeded())
        assertFalse(proxy.enable(7890))
        assertEquals("{}", paths.proxyBackupFile.readText())
        val invalidRoot = DesktopPaths(tmp.newFile())
        assertFalse(WindowsSystemProxy(invalidRoot, true) { _, env ->
            assertTrue(env.isEmpty())
            0 to encoded
        }.enable(7890))
    }

    @Test fun partialApplyRollsBackAndFailedRestoreIsRetriedOnRecovery() = runBlocking {
        val writes = mutableListOf<SystemProxySnapshot>()
        var success = false
        val proxy = WindowsSystemProxy(paths, true) { _, env ->
            if (env.isEmpty()) 0 to encoded else {
                writes += Json.decodeFromString(SystemProxySnapshot.serializer(), env.getValue("WISP_PROXY_SNAPSHOT"))
                (if (success) 0 else 1) to ""
            }
        }
        assertFalse(proxy.enable(7890))
        assertEquals("127.0.0.1:7890", writes.first().proxyServer)
        assertEquals(original, writes.last())
        assertTrue(paths.proxyBackupFile.isFile)
        success = true
        assertTrue(proxy.recoverIfNeeded())
        assertEquals(3, writes.size)
        assertEquals(original, writes.last())
        assertFalse(paths.proxyBackupFile.exists())
    }

    @Test fun windowsScriptsParseAndTransportUnicodeWithoutChangingSystemProxy() = runBlocking {
        assumeTrue(WindowsSystemProxy.isWindows())
        val scripts = mutableListOf<String>()
        val proxy = WindowsSystemProxy(paths, true) { script, _ -> scripts += script; 0 to encoded }
        assertTrue(proxy.enable(7890))
        for (script in scripts) {
            // Parse, verify command parameter binding (e.g. New-ItemProperty -PropertyType), never change system proxy.
            assertFalse(script.contains("Set-ItemProperty -Path \$reg -Name \$name -Type"))
            val result = runPowerShell(
                "[void][scriptblock]::Create(\$env:SCRIPT); if (-not ((Get-Command New-ItemProperty).Parameters.Keys -contains 'PropertyType')) { throw 'missing PropertyType' }; Write-Output \$env:TEXT",
                mapOf("SCRIPT" to script, "TEXT" to encoded),
            )
            assertEquals(0, result.first)
            assertEquals(encoded, result.second.trim())
        }
        assertNotEquals(0, runPowerShell("Write-Error 'failure'; exit 0", emptyMap()).first)
    }

    @Test fun powershellBindsUnicodeDwordAndMissingValuesWithoutTouchingRegistry() = runBlocking {
        assumeTrue(WindowsSystemProxy.isWindows())
        val scripts = mutableListOf<String>()
        val proxy = WindowsSystemProxy(paths, true) { script, _ -> scripts += script; 0 to encoded }
        assertTrue(proxy.enable(7890))
        // Run just the conversion loop against fake cmdlets and a non-registry path.
        val loop = scripts.last().substringAfter("Internet Settings'").substringBefore("Add-Type")
        assertTrue(loop.contains("ConvertFrom-Json") && !loop.contains("HKCU"))
        val script = """
            if ([Console]::In.Read() -ne -1) { throw 'expected closed stdin' }
            ${'$'}reg = 'mock:'
            function New-ItemProperty(${'$'}Path, ${'$'}Name, ${'$'}PropertyType, ${'$'}Value, [switch]${'$'}Force) {
                if (!${'$'}Force) { throw 'missing Force' }
                [Console]::WriteLine("${'$'}Name ${'$'}PropertyType ${'$'}Value")
            }
            function Get-Item {
                ${'$'}key = [PSCustomObject]@{}
                Add-Member -InputObject ${'$'}key -MemberType ScriptMethod -Name GetValueNames -Value { 'ProxyOverride' }
                return ${'$'}key
            }
            function Remove-ItemProperty(${'$'}Path, ${'$'}Name) { [Console]::WriteLine("remove ${'$'}Name") }
            $loop
        """.trimIndent()
        val (code, output) = runPowerShell(script, mapOf("WISP_PROXY_SNAPSHOT" to encoded))
        assertEquals(0, code)
        assertEquals(listOf("ProxyServer String 旧代理:8080", "remove ProxyOverride", "ProxyEnable DWord 0"), output.trim().lines())
    }

    @Test fun failedReloadRestoresProxyAndShutdownPreventsFurtherStarts() = runBlocking {
        val manager = SingBoxProcessManager(paths)
        assumeTrue(File("bin/sing-box.exe").isFile || File("desktop/bin/sing-box.exe").isFile)
        val settings = DesktopSettingsStore(paths)
        val port = ServerSocket(0).use { it.localPort }
        assertTrue(settings.update { it.copy(mixedPort = port) })
        val profiles = DesktopProfileStore(paths)
        profiles.importFromText("socks://dXNlcjpwYXNz@198.51.100.10:1080#Test", "Test").getOrThrow()
        val writes = mutableListOf<String>()
        val proxy = WindowsSystemProxy(paths, true) { _, env ->
            env["WISP_PROXY_SNAPSHOT"]?.let { writes += it }
            0 to encoded
        }
        // Keep background observers and external connectivity probes parked.
        val scope = CoroutineScope(StandardTestDispatcher())
        val controller = DesktopEngineController(scope, settings, profiles, DesktopPolicyStore(paths), proxy, manager)
        try {
            assertTrue(controller.start())
            assertTrue(controller.state.value.trafficHistory.isEmpty())
            val session = checkNotNull(manager.current())
            assertTrue(checkNotNull(session.apiClient.fetchConnections()).memory > 0)
            assertTrue(settings.update { it.copy(mixedPort = if (port == 7890) 7891 else 7890, directDns = "not a DNS server") })
            assertEquals(port, controller.runningMixedPort())
            controller.reloadIfRunning()
            assertNull(controller.runningMixedPort())
            assertFalse(session.isAlive())
            assertNull(manager.current())
            assertEquals(EnginePhase.ERROR, controller.state.value.phase)
            assertEquals(encoded, writes.last())
            assertFalse(paths.proxyBackupFile.exists())
            controller.shutdown()
            assertFalse(controller.start())
            assertEquals(EnginePhase.STOPPED, controller.state.value.phase)
        } finally {
            scope.cancel()
            controller.shutdown()
        }
    }

    @Test fun oldExitCallbackCannotDisableReplacementOrLeaveDeletedProfileRunning() = runBlocking {
        assumeTrue(File("bin/sing-box.exe").isFile || File("desktop/bin/sing-box.exe").isFile)
        val manager = SingBoxProcessManager(paths)
        val settings = DesktopSettingsStore(paths)
        assertTrue(settings.update { it.copy(mixedPort = ServerSocket(0).use { socket -> socket.localPort }) })
        val profiles = DesktopProfileStore(paths)
        val profile = profiles.importFromText("socks://dXNlcjpwYXNz@198.51.100.10:1080#Test", "Test").getOrThrow()
        val proxy = WindowsSystemProxy(paths, true) { _, _ -> 0 to encoded }
        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(dispatcher)
        val controller = DesktopEngineController(scope, settings, profiles, DesktopPolicyStore(paths), proxy, manager)
        try {
            assertTrue(controller.start())
            val job = scope.coroutineContext[Job]!!
            val observers = job.children.toSet()
            checkNotNull(manager.current()?.process).destroyForcibly()
            val exitHandler = withTimeout(5000) {
                while (job.children.none { it !in observers }) delay(10)
                job.children.first { it !in observers }
            }
            // The old process is gone, but its notification is still queued.
            assertTrue(controller.start())
            dispatcher.scheduler.drainUntilComplete(exitHandler)
            assertTrue(controller.state.value.isRunning)
            assertTrue(paths.proxyBackupFile.isFile)
            val replacement = checkNotNull(manager.current())
            assertTrue(profiles.deleteProfile(profile.meta.id))
            controller.reloadIfRunning()
            assertFalse(replacement.isAlive())
            assertFalse(paths.proxyBackupFile.exists())
            assertEquals(EnginePhase.STOPPED, controller.state.value.phase)
        } finally {
            scope.cancel()
            controller.shutdown()
        }
    }

    @Test fun cancelledStartupAndConcurrentShutdownCannotLeaveAProcessOrProxy() = runBlocking {
        assumeTrue(File("bin/sing-box.exe").isFile || File("desktop/bin/sing-box.exe").isFile)
        val manager = SingBoxProcessManager(paths)
        val settings = DesktopSettingsStore(paths)
        assertTrue(settings.update { it.copy(mixedPort = ServerSocket(0).use { socket -> socket.localPort }) })
        val profiles = DesktopProfileStore(paths)
        profiles.importFromText("socks://dXNlcjpwYXNz@198.51.100.10:1080#Test", "Test").getOrThrow()
        val applying = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val proxy = WindowsSystemProxy(paths, true) { _, env ->
            if (env.isNotEmpty() && env.values.single() != encoded) {
                applying.countDown()
                check(resume.await(10, TimeUnit.SECONDS))
            }
            0 to encoded
        }
        val scope = CoroutineScope(StandardTestDispatcher())
        val controller = DesktopEngineController(scope, settings, profiles, DesktopPolicyStore(paths), proxy, manager)
        try {
            val startup = launch(Dispatchers.Default) { controller.start() }
            assertTrue(applying.await(10, TimeUnit.SECONDS))
            val proc = checkNotNull(manager.current()?.process)
            startup.cancel()
            val closing = launch(Dispatchers.Default) { controller.shutdown() }
            resume.countDown()
            withTimeout(5000) { startup.join(); closing.join() }
            assertFalse(proc.isAlive)
            assertFalse(paths.proxyBackupFile.exists())
            assertEquals(EnginePhase.STOPPED, controller.state.value.phase)
        } finally {
            resume.countDown()
            scope.cancel()
            controller.shutdown()
        }
    }

    @Test fun repeatedTrayStartFailuresAreDistinctNotifications() = runBlocking {
        val controller = DesktopEngineController(this, DesktopSettingsStore(paths), DesktopProfileStore(paths),
            DesktopPolicyStore(paths), WindowsSystemProxy(paths, false), SingBoxProcessManager(paths))
        controller.setRunning(true).join()
        val first = controller.state.value
        controller.setRunning(true).join()
        val second = controller.state.value
        assertNotNull(first.lastError)
        assertEquals(first.lastError, second.lastError)
        assertTrue(second.errorSequence > first.errorSequence)
    }

    @Test fun staleTrayStopDoesNotAttemptToStartTheEngine() = runBlocking {
        val controller = DesktopEngineController(this, DesktopSettingsStore(paths), DesktopProfileStore(paths),
            DesktopPolicyStore(paths), WindowsSystemProxy(paths, false), SingBoxProcessManager(paths))
        // Without a profile an accidental Start would transition to ERROR.
        controller.setRunning(false).join()
        assertEquals(EnginePhase.STOPPED, controller.state.value.phase)
        assertNull(controller.state.value.lastError)
    }

    @Test fun failedRuleWriteIsReportedAndDoesNotPublishTheEdit() = runBlocking {
        val policies = DesktopPolicyStore(paths)
        val controller = DesktopEngineController(this, DesktopSettingsStore(paths), DesktopProfileStore(paths),
            policies, WindowsSystemProxy(paths, false), SingBoxProcessManager(paths))
        check(paths.policyFile.mkdirs())
        paths.policyFile.resolve("block").writeText("nonempty")
        assertFalse(controller.addQuickDomainRule("example.org", Targets.DIRECT).await())
        assertTrue(policies.current().global.personalRules.isEmpty())
    }

    @Test fun cancellingTheDialogDoesNotCancelAnAcceptedEditOrItsReload() = runBlocking {
        assumeTrue(File("bin/sing-box.exe").isFile || File("desktop/bin/sing-box.exe").isFile)
        val settings = DesktopSettingsStore(paths)
        assertTrue(settings.update { it.copy(mixedPort = ServerSocket(0).use { socket -> socket.localPort }) })
        val profiles = DesktopProfileStore(paths)
        val profile = profiles.importFromText("socks://dXNlcjpwYXNz@198.51.100.10:1080#Test", "Test").getOrThrow()
        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(dispatcher)
        val proxy = WindowsSystemProxy(paths, true) { _, _ -> 0 to encoded }
        val controller = DesktopEngineController(scope, settings, profiles, DesktopPolicyStore(paths), proxy, SingBoxProcessManager(paths))
        val resume = CompletableDeferred<Unit>()
        try {
            assertTrue(controller.start())
            val edit = controller.saveAndReload {
                resume.await()
                profiles.deleteProfile(profile.meta.id)
            }
            dispatcher.scheduler.runCurrent()
            val dialog = launch(start = CoroutineStart.UNDISPATCHED) { edit.await() }
            dialog.cancel()
            dialog.join()
            resume.complete(Unit)
            dispatcher.scheduler.drainUntilComplete(edit)
            assertTrue(edit.await())
            assertEquals(EnginePhase.STOPPED, controller.state.value.phase)
            assertFalse(paths.proxyBackupFile.exists())
        } finally {
            scope.cancel()
            controller.shutdown()
        }
    }

    @Test fun quickRuleDoesNotDeleteOtherTypesOrTruncateIpv6() = runBlocking {
        val policies = DesktopPolicyStore(paths)
        val exact = PersonalRule("one", RuleTypes.DOMAIN, "example.org", Targets.DIRECT)
        policies.update { it.copy(global = it.global.copy(personalRules = listOf(exact))) }
        val controller = DesktopEngineController(this, DesktopSettingsStore(paths), DesktopProfileStore(paths),
            policies, WindowsSystemProxy(paths, false), SingBoxProcessManager(paths))
        controller.addQuickDomainRule("example.org", Targets.REJECT)
        controller.addQuickDomainRule("2001:db8::1", Targets.REJECT)
        coroutineContext[Job]!!.children.toList().forEach { it.join() }
        assertEquals(listOf(RuleTypes.DOMAIN_SUFFIX, RuleTypes.DOMAIN), policies.current().global.personalRules.map { it.type })
        assertEquals(exact, policies.current().global.personalRules.last())
    }

    @Test fun quickProcessRuleValidatesAndReplacesExistingProcessRule() = runBlocking {
        val policies = DesktopPolicyStore(paths)
        val controller = DesktopEngineController(this, DesktopSettingsStore(paths), DesktopProfileStore(paths),
            policies, WindowsSystemProxy(paths, false), SingBoxProcessManager(paths))
        assertFalse(controller.addQuickProcessRule("", Targets.DIRECT).await())
        assertFalse(controller.addQuickProcessRule("未知进程", Targets.DIRECT).await())
        assertFalse(controller.addQuickProcessRule("C:\\Windows\\notepad.exe", Targets.DIRECT).await())
        assertTrue(controller.addQuickProcessRule("Code.exe", Targets.DIRECT).await())
        for (invalid in listOf("..", "*.exe", "a:b", "foo\nbar.exe", "x".repeat(256))) {
            assertFalse(controller.addQuickProcessRule(invalid, Targets.REJECT).await())
        }
        assertFalse(controller.addQuickProcessRule("Code.exe", "NODE:profile-only").await())
        assertEquals(mapOf("Code.exe" to Targets.DIRECT), policies.current().global.appPolicies)
        assertTrue(controller.addQuickProcessRule("code.exe", com.wisp.core.policy.PolicyTargets.PROXY).await())
        val appPolicies = policies.current().global.appPolicies
        assertEquals(1, appPolicies.size)
        assertEquals(com.wisp.core.policy.PolicyTargets.PROXY, appPolicies["code.exe"])
    }

    @Test fun appendingBackupExtensionRequiresConsentForTheActualDestination() {
        val chosen = File(tmp.root, "saved")
        val existing = tmp.newFile("saved.wisp")
        assertNull(com.wisp.desktop.ui.dialogs.backupDestination(chosen) { false })
        assertEquals(existing, com.wisp.desktop.ui.dialogs.backupDestination(chosen) { it == existing })
        assertEquals(existing, com.wisp.desktop.ui.dialogs.backupDestination(existing) { error("Already confirmed") })
    }

    @Test fun incompleteExportPreservesPreviousFileAndFailedProfileRestoreIsReported() = runBlocking {
        val graph = com.wisp.desktop.runtime.DesktopAppGraph(paths)
        graph.initialize()
        try {
            val backup = File(tmp.root, "copy.wisp").apply { writeText("previous") }
            val profile = graph.profileStore.importFromText("socks://198.51.100.10:1080#NodeA", "Test").getOrThrow()
            val file = File(paths.profilesDir, "${profile.meta.configVersion}.wisp.json")
            file.appendText(" ".repeat(VaultPayload.MAX_MANUAL_RAW_BYTES))
            assertTrue(graph.exportOfflineBackup(backup, "backup-pass").isFailure)
            assertEquals("previous", backup.readText())
            val broken = VaultProfileEntry("new", "Broken", rawContent = "not a profile")
            val snapshot = WispOfflineSnapshot(vault = VaultPayload(profiles = listOf(broken)))
            backup.writeText(WispOfflineBackupCrypto.seal(snapshot, "backup-pass"))
            val error = graph.importOfflineBackup(backup, "backup-pass").exceptionOrNull()
            assertTrue(error?.message.orEmpty().contains("1 个配置导入失败"))
        } finally {
            graph.shutdown()
        }
    }

    @Test fun offlineEncryptedBackupExportsAndRestoresPoliciesAndProfiles() = runBlocking {
        val dirA = tmp.newFolder("backup_src")
        val dirB = tmp.newFolder("backup_dst")
        val backupFile = File(tmp.root, "snapshot.wisp")
        val graphA = com.wisp.desktop.runtime.DesktopAppGraph(DesktopPaths(dirA))
        val graphB = com.wisp.desktop.runtime.DesktopAppGraph(DesktopPaths(dirB))
        try {
            graphA.initialize()
            graphB.initialize()
            graphA.profileStore.importFromText("socks://198.51.100.10:1080#NodeA", "Profile A").getOrThrow()
            assertTrue(graphA.controller.addQuickDomainRule("openai.com", com.wisp.core.policy.PolicyTargets.PROXY).await())
            assertTrue(graphA.exportOfflineBackup(backupFile, "secret-pass-99").isSuccess)
            assertTrue(backupFile.isFile)
            assertTrue(graphB.importOfflineBackup(backupFile, "wrong-pass").isFailure)
            val imported = graphB.importOfflineBackup(backupFile, "secret-pass-99").getOrThrow()
            assertEquals(1, imported)
            assertTrue(graphB.policyStore.current().global.personalRules.any { it.value == "openai.com" })
            assertEquals(1, graphB.profileStore.state.value.profiles.size)
        } finally {
            graphA.shutdown()
            graphB.shutdown()
        }
    }
}
