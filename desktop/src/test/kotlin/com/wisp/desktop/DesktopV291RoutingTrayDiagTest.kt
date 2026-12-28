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
import com.wisp.desktop.runtime.SystemProxySnapshot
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
            settings = EffectiveSettings(enableTun = false, enableMixedInbound = true, tunStack = settings.tunStack),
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
        // Perimeter edge pixel differs when TUN luminous rim is active.
        assertNotEquals(rule.getRGB(16, 2), ruleTun.getRGB(16, 2))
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
