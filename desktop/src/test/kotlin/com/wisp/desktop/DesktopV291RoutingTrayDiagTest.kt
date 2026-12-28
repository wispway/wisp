package com.wisp.desktop

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.Scheme
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.data.DesktopProfileMeta
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.DesktopSettingsStore
import com.wisp.desktop.data.EnginePhase
import com.wisp.desktop.data.LiveConnection
import com.wisp.desktop.data.LoadedDesktopProfile
import com.wisp.desktop.runtime.DesktopDiagnosticsExporter
import com.wisp.desktop.runtime.DesktopSelfCheck
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.DesktopUpdateInfo
import com.wisp.desktop.runtime.SelfCheckFixAction
import com.wisp.desktop.runtime.SelfCheckSeverity
import com.wisp.desktop.runtime.DesktopEngineController
import com.wisp.desktop.runtime.SingBoxProcessManager
import com.wisp.desktop.runtime.SystemProxySnapshot
import com.wisp.desktop.runtime.WindowsSystemProxy
import com.wisp.desktop.ui.dialogs.backupDestination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assume.assumeTrue
import java.net.ServerSocket
import com.wisp.desktop.ui.TrayVisualState
import com.wisp.desktop.ui.WispTrayIconRenderer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class DesktopV291RoutingTrayDiagTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun sampleConfig(): WispConfig = WispConfig(
        id = "p1",
        name = "Sample",
        nodes = listOf(
            Node(
                id = "n1",
                name = "JP-1",
                type = NodeTypes.SHADOWSOCKS,
                server = "example.com",
                port = 443,
                params = NodeParams(method = "aes-128-gcm", password = "pw"),
            ),
        ),
        groups = emptyList(),
        rules = emptyList(),
        defaultProxy = "n1",
    )

    @Test
    fun desktopDefaultsUseSmartSchemeAndGvisorAndScopedSniff() {
        val settings = DesktopSettings()
        assertEquals(Scheme.SMART, settings.routingScheme)
        assertEquals(EffectiveSettings.TUN_STACK_GVISOR, settings.tunStack)

        val compiled = Compiler.compile(
            config = sampleConfig(),
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(
                enableTun = false,
                enableMixedInbound = true,
                tunStack = settings.tunStack,
                ipv6Enabled = settings.ipv6Enabled,
            ),
            scheme = Scheme.normalize(settings.routingScheme),
        )
        val root = Json.parseToJsonElement(compiled.configJson).jsonObject
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray
        val sniff = rules.first { it.jsonObject["action"]?.jsonPrimitive?.content == "sniff" }.jsonObject
        assertEquals("100ms", sniff["timeout"]?.jsonPrimitive?.content)
        val sniffers = sniff["sniffer"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("http", "tls", "quic", "dns"), sniffers)

        // Smart scheme emits bundled domestic domains & IPs and direct DNS exception.
        val ruleSets = root["route"]!!.jsonObject["rule_set"]!!.jsonArray.map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertTrue(Compiler.POLICY_DOMESTIC_DOMAINS_TAG in ruleSets)
        assertTrue(Compiler.POLICY_DOMESTIC_IPS_TAG in ruleSets)

        // Pure System Proxy mode (enableTun = false) omits auto_detect_interface and enforces ipv4_only resolver.
        val route = root["route"]!!.jsonObject
        assertFalse(route.containsKey("auto_detect_interface"))
        val defaultResolver = route["default_domain_resolver"]!!.jsonObject
        assertEquals(Compiler.DNS_DIRECT, defaultResolver["server"]?.jsonPrimitive?.content)
        assertEquals("ipv4_only", defaultResolver["strategy"]?.jsonPrimitive?.content)

        // TUN mode keeps auto_detect_interface = true to prevent routing loops.
        val tunCompiled = Compiler.compile(
            config = sampleConfig(),
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(enableTun = true, enableMixedInbound = true, tunStack = settings.tunStack),
            scheme = Scheme.normalize(settings.routingScheme),
        )
        val tunRoute = Json.parseToJsonElement(tunCompiled.configJson).jsonObject["route"]!!.jsonObject
        assertEquals("true", tunRoute["auto_detect_interface"]?.jsonPrimitive?.content)
    }

    @Test
    fun legacyMixedTunStackMigratesOnceToGvisor() = runBlocking {
        val paths = DesktopPaths(tmp.root)
        paths.settingsFile.parentFile?.mkdirs()
        paths.settingsFile.writeText("""{"tunStack":"mixed","mode":"RULE"}""", Charsets.UTF_8)

        val store = DesktopSettingsStore(paths)
        store.initialize()
        assertEquals(EffectiveSettings.TUN_STACK_GVISOR, store.current().tunStack)
        assertTrue(store.current().tunStackMigratedV291)

        // Subsequent manual selection of mixed must be respected.
        assertTrue(store.update { it.copy(tunStack = EffectiveSettings.TUN_STACK_MIXED) })
        val store2 = DesktopSettingsStore(paths)
        store2.initialize()
        assertEquals(EffectiveSettings.TUN_STACK_MIXED, store2.current().tunStack)
    }

    @Test
    fun trayIconRendererDistinguishesModesAndTunRing() {
        assertEquals(TrayVisualState.STOPPED, WispTrayIconRenderer.resolveState(false, ProxyMode.RULE))
        assertEquals(TrayVisualState.RULE_PROXY, WispTrayIconRenderer.resolveState(true, ProxyMode.RULE))
        assertEquals(TrayVisualState.GLOBAL_PROXY, WispTrayIconRenderer.resolveState(true, ProxyMode.GLOBAL))
        assertEquals(TrayVisualState.DIRECT, WispTrayIconRenderer.resolveState(false, ProxyMode.DIRECT))
        assertEquals(TrayVisualState.DIRECT, WispTrayIconRenderer.resolveState(true, ProxyMode.DIRECT))

        val stopped = WispTrayIconRenderer.render(TrayVisualState.STOPPED, tunActive = false, size = 32)
        val rule = WispTrayIconRenderer.render(TrayVisualState.RULE_PROXY, tunActive = false, size = 32)
        val global = WispTrayIconRenderer.render(TrayVisualState.GLOBAL_PROXY, tunActive = false, size = 32)
        val direct = WispTrayIconRenderer.render(TrayVisualState.DIRECT, tunActive = false, size = 32)
        val ruleTun = WispTrayIconRenderer.render(TrayVisualState.RULE_PROXY, tunActive = true, size = 32)

        // Sample upper-left squircle fill pixel to confirm visually distinct palette per state.
        assertNotEquals(stopped.getRGB(8, 8), rule.getRGB(8, 8))
        assertNotEquals(rule.getRGB(8, 8), global.getRGB(8, 8))
        assertNotEquals(global.getRGB(8, 8), direct.getRGB(8, 8))
        // Bottom-right corner dot pixel differs when TUN virtual adapter is active.
        assertNotEquals(rule.getRGB(26, 26), ruleTun.getRGB(26, 26))

        val multi = WispTrayIconRenderer.iconFor(running = true, mode = ProxyMode.GLOBAL, tunEnabled = true)
        assertTrue(multi is java.awt.image.MultiResolutionImage)
        assertEquals(7, (multi as java.awt.image.MultiResolutionImage).resolutionVariants.size)
    }

    @Test
    fun selfCheckDetectsSystemProxyTamperAndZeroByteStallsAndExportsSanitizedReport() {
        val now = 100_000L
        val cfg = sampleConfig()
        val profiles = DesktopProfileState(
            profiles = listOf(DesktopProfileMeta(id = "p1", name = "SecretSubName", nodeCount = 1)),
            activeProfileId = "p1",
            activeProfile = LoadedDesktopProfile(DesktopProfileMeta(id = "p1", name = "SecretSubName", nodeCount = 1), cfg),
        )
        val runtime = DesktopRuntimeState(
            phase = EnginePhase.RUNNING,
            connections = listOf(
                LiveConnection(
                    id = "c1",
                    process = "AyuGram.exe",
                    host = "149.154.171.255",
                    port = "443",
                    network = "TCP",
                    rule = "final",
                    rulePayload = "",
                    chains = listOf("n1"),
                    downloadBytes = 0L,
                    uploadBytes = 0L,
                    startEpochMs = now - 5_000L,
                ),
            ),
        )
        val settings = DesktopSettings(mode = ProxyMode.RULE, systemProxy = true, tunEnabled = false, mixedPort = 7890)
        val report = DesktopSelfCheck.run(
            settings = settings,
            profiles = profiles,
            runtime = runtime,
            runningMixedPort = 7890,
            systemProxyReader = { SystemProxySnapshot(1, "127.0.0.1:10809", null) },
            connectivityProbe = { true to 120L },
            nowMs = now,
        )

        val takeover = report.items.first { it.id == "takeover" }
        assertEquals(SelfCheckSeverity.ERROR, takeover.severity)
        assertEquals(SelfCheckFixAction.REPAIR_SYSTEM_PROXY, takeover.fixAction)
        assertEquals(1, report.stalledZeroByteCount)
        assertEquals(listOf("AyuGram.exe"), report.stalledProcesses)

        val shareable = DesktopDiagnosticsExporter.buildShareableReport(
            settings = settings,
            profiles = profiles,
            runtime = runtime,
            selfCheck = report,
            logs = listOf("WARN timeout password=super_secret_pw"),
        )
        assertTrue(shareable.contains("AyuGram.exe"))
        assertFalse(shareable.contains("SecretSubName"))
        assertFalse(shareable.contains("super_secret_pw"))
        assertFalse(shareable.contains("149.154.171.255"))

        val zipFile = File(tmp.root, "self-check-diag.zip")
        DesktopDiagnosticsExporter.exportZip(
            destination = zipFile,
            settings = settings,
            profiles = profiles,
            policy = com.wisp.desktop.data.DesktopPolicyState(),
            runtime = runtime,
            logs = listOf("WARN timeout"),
            selfCheck = report,
        ).getOrThrow()
        ZipFile(zipFile).use { zf ->
            val sc = zf.getInputStream(zf.getEntry("self-check.txt")).bufferedReader().readText()
            assertTrue(sc.contains("AyuGram.exe"))
            assertFalse(sc.contains("SecretSubName"))
        }
    }

    @Test
    fun swingExportConfirmsExactAndImplicitZipNames() {
        val target = tmp.newFile("diag.ZIP").apply { writeText("keep") }
        for (chosen in listOf(target, File(tmp.root, "diag"))) {
            var prompted: File? = null
            val result = backupDestination(chosen, ".ZIP", exactPathConfirmed = false) {
                prompted = it
                false
            }
            assertEquals(target, prompted)
            assertEquals(null, result)
            assertEquals(target, backupDestination(chosen, ".ZIP", exactPathConfirmed = false) { true })
        }
        assertEquals("keep", target.readText())
    }

    @Test
    fun selfCheckNeverProbesSavedPortOrReportsItAsLive() {
        val probed = mutableListOf<Int>()
        fun checkPort(port: Int?) = DesktopSelfCheck.run(
            DesktopSettings(mixedPort = 7890, routingScheme = Scheme.PROXY_ONLY), DesktopProfileState(),
            DesktopRuntimeState(phase = EnginePhase.RUNNING), port,
            systemProxyReader = { SystemProxySnapshot(1, "127.0.0.1:7890", null) },
            connectivityProbe = { probed += it; true to 10L },
        )
        for (port in listOf(null, 0, 65536)) {
            val report = checkPort(port)
            assertEquals("other", report.systemProxyActual)
            assertEquals(SelfCheckFixAction.NONE, report.items.single { it.id == "takeover" }.fixAction)
            assertEquals(null, report.probeLatencyMs)
        }
        val live = checkPort(7891)
        assertEquals(listOf(7891), probed)
        assertEquals(10L, live.probeLatencyMs)
        assertFalse(live.items.single { it.id == "node" }.summary.contains("节点"))
    }

    @Test
    fun shareableCheckUsesStructuredSignalsNotRawUiFields() {
        val settings = DesktopSettings()
        val profiles = DesktopProfileState()
        val runtime = DesktopRuntimeState()
        val report = DesktopSelfCheck.run(settings, profiles, runtime, null, systemProxyReader = { null })
        val untrusted = report.copy(
            systemProxyActual = "secret.example:1234",
            stalledProcesses = listOf("203.0.113.7", "203.0.113.7.exe", "Browser.exe"),
            items = report.items.map { it.copy(title = "secret", summary = "https://secret.example/203.0.113.7") },
        )
        val text = DesktopDiagnosticsExporter.buildShareableReport(
            settings, profiles, runtime, untrusted, listOf("WARN timeout http://localhost:7890"),
        )
        assertFalse(text.contains("secret"))
        assertFalse(text.contains("203.0.113.7"))
        assertFalse(text.contains("://"))
        assertTrue(text.contains("warn timeout"))
        assertTrue(text.contains("Browser.exe"))
        assertTrue(text.contains("[ERR]"))
    }

    @Test
    fun repairUsesLivePortAndRejectsStaleActions() = runBlocking {
        assumeTrue(File("bin/sing-box.exe").isFile || File("desktop/bin/sing-box.exe").isFile)
        val paths = DesktopPaths(tmp.root)
        val settings = DesktopSettingsStore(paths)
        val port = ServerSocket(0).use { it.localPort }
        assertTrue(settings.update { it.copy(mixedPort = port, systemProxy = false) })
        val profiles = DesktopProfileStore(paths)
        profiles.importFromText("socks://dXNlcjpwYXNz@198.51.100.10:1080#Test", "Test").getOrThrow()
        val writes = mutableListOf<String>()
        val proxy = WindowsSystemProxy(paths, true) { _, env ->
            env["WISP_PROXY_SNAPSHOT"]?.let { writes += it }
            0 to """{"proxyEnable":0,"proxyServer":null,"proxyOverride":null}"""
        }
        // Park observers and network probes. Registry writes only hit the fake above.
        val scope = CoroutineScope(StandardTestDispatcher())
        val controller = DesktopEngineController(scope, settings, profiles, DesktopPolicyStore(paths), proxy, SingBoxProcessManager(paths))
        try {
            assertFalse(controller.applySelfCheckFix(SelfCheckFixAction.REPAIR_SYSTEM_PROXY))
            assertFalse(settings.current().systemProxy)
            assertTrue(controller.applySelfCheckFix(SelfCheckFixAction.START_PROXY))
            assertTrue(settings.update { it.copy(mixedPort = if (port == 7890) 7891 else 7890) })
            assertTrue(controller.applySelfCheckFix(SelfCheckFixAction.REPAIR_SYSTEM_PROXY))
            assertTrue(settings.current().systemProxy)
            assertTrue(writes.single().contains("127.0.0.1:$port"))
            assertFalse(controller.applySelfCheckFix(SelfCheckFixAction.DISABLE_CONFLICTING_SYSTEM_PROXY))
            assertTrue(settings.current().systemProxy)
            assertEquals(1, writes.size)
        } finally {
            scope.cancel()
            controller.shutdown()
        }
    }

    @Test
    fun updateCheckerPicksNewerVersionAcrossServerAndGitHub() {
        val olderServer = DesktopUpdateInfo("2.8.0", "old", "https://wisp.papicure.de/a.exe", isNewer = false)
        val newerGitHub = DesktopUpdateInfo("2.9.0", "new", "https://github.com/wispway/wisp/releases/a.exe", isNewer = true)
        val picked = DesktopUpdateChecker.pickPreferredUpdate(Result.success(olderServer), Result.success(newerGitHub)).getOrThrow()
        assertEquals("2.9.0", picked.versionName)

        // When versions match, self-hosted server mirror wins.
        val sameServer = DesktopUpdateInfo("2.9.0", "srv", "https://wisp.papicure.de/b.exe", isNewer = true)
        val tied = DesktopUpdateChecker.pickPreferredUpdate(Result.success(sameServer), Result.success(newerGitHub)).getOrThrow()
        assertEquals("https://wisp.papicure.de/b.exe", tied.downloadUrl)
    }
}
