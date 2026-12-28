package com.wisp.desktop

import com.wisp.desktop.cloud.DesktopCloudConfig
import com.wisp.desktop.cloud.DesktopAnnouncement
import com.wisp.core.compile.PerAppMode
import com.wisp.desktop.data.EgressInfo
import com.wisp.desktop.ui.dialogs.backupDestination
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.runtime.DesktopDiagnosticsExporter
import com.wisp.desktop.runtime.DesktopPolicyDataUpdater
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.util.Hashing
import com.wisp.desktop.runtime.DesktopPolicyUpdateResult
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class DesktopV270FeaturesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun builtInCloudBaseUrlDefaultsToOfficialDomain() {
        assertEquals("https://wisp.papicure.de", DesktopCloudConfig.BUILT_IN_SERVER_URL)
    }

    @Test
    fun exeInstallerUsesSilentAutoRelaunchFlagsWhileMsiUsesMsiexec() {
        val exe = File(tmp.root, "Wisp-2.7.0-windows-x64-setup.exe")
        val silentCmd = DesktopUpdateChecker.installerCommand(exe, silent = true)
        assertEquals(exe.absolutePath, silentCmd.first())
        assertTrue(silentCmd.contains("/SILENT"))
        assertTrue(silentCmd.contains("/CLOSEAPPLICATIONS"))
        assertTrue(silentCmd.contains("/WISPUPDATEPID=${ProcessHandle.current().pid()}"))
        assertEquals(listOf(exe.absolutePath), DesktopUpdateChecker.installerCommand(exe, silent = false))

        val msi = File(tmp.root, "Wisp-2.7.0.msi")
        val msiCmd = DesktopUpdateChecker.installerCommand(msi, silent = true)
        assertEquals(listOf("msiexec", "/i", msi.absolutePath), msiCmd)
    }

    @Test
    fun diagnosticsExporterRedactsSecretsAndWritesValidZip() {
        val rawLog = "Authorization: Bearer secret_jwt_123 password=my_pw https://sub.secret.example/token?a=1 http://127.0.0.1:7890"
        val clean = DesktopDiagnosticsExporter.sanitizeLogLine(rawLog)
        assertFalse(clean.contains("secret_jwt_123"))
        assertFalse(clean.contains("my_pw"))
        assertFalse(clean.contains("sub.secret.example"))
        assertTrue(clean.contains("http://127.0.0.1:7890"))

        val outZip = File(tmp.root, "diag.zip")
        val exported = DesktopDiagnosticsExporter.exportZip(
            destination = outZip,
            settings = DesktopSettings(),
            profiles = DesktopProfileState(),
            policy = DesktopPolicyState(),
            runtime = DesktopRuntimeState(),
            logs = listOf(rawLog),
        ).getOrThrow()
        assertTrue(exported.isFile)
        ZipFile(exported).use { zf ->
            val summary = zf.getInputStream(zf.getEntry("summary.txt")).bufferedReader().readText()
            val logs = zf.getInputStream(zf.getEntry("runtime-logs.txt")).bufferedReader().readText()
            assertTrue(summary.contains("appVersion=${DesktopUpdateChecker.CURRENT_VERSION}"))
            assertFalse(logs.contains("secret_jwt_123"))
        }
    }

    @Test
    fun policyDataUpdaterValidatesManifestAndVersionComparison() {
        val sha = "a".repeat(64)
        val valid = DesktopPolicyDataUpdater.parseManifest(
            """{"version":"2027-01-01","files":[{"name":"domestic_domains.txt","url":"https://wisp.papicure.de/d.txt","sha256":"$sha"}]}""",
        )
        assertNotNull(valid)
        assertNull(
            DesktopPolicyDataUpdater.parseManifest(
                """{"version":"2027-01-01","files":[{"name":"d.txt","url":"http://evil.example/d.txt","sha256":"$sha"}]}""",
            ),
        )
        assertTrue(DesktopPolicyDataUpdater.isNewerVersion("2027-01-02", "2026-12-28"))
        assertFalse(DesktopPolicyDataUpdater.isNewerVersion("2026-12-28", "2026-12-28"))
    }

    @Test fun zipUsesConfirmedDestinationAndCannotClobberSiblingTemporaryFiles() {
        val chosen = File(tmp.root, "diag")
        val target = tmp.newFile("diag.zip")
        val unrelated = tmp.newFile("diag.zip.tmp").apply { writeText("keep") }
        assertNull(backupDestination(chosen, ".zip") { false })
        assertEquals(target, backupDestination(chosen, ".zip") { it == target })
        val runtime = DesktopRuntimeState(singBoxVersion = "1.0\nsecret", egress = EgressInfo(org = "private org"))
        val logs = listOf(
            "WARN dns timeout {\"password\":\"private value\"} Authorization: Basic Zm9vOmJhcg==",
            "ss://private@host vless://private@host HTTP://LOCALHOST/private http://127.0.0.1.evil/token",
            "http://localhost:9090/?token=private 123e4567-e89b-12d3-a456-426614174000",
        )
        DesktopDiagnosticsExporter.exportZip(target, DesktopSettings(), DesktopProfileState(), DesktopPolicyState(), runtime, logs).getOrThrow()
        assertEquals("keep", unrelated.readText())
        ZipFile(target).use { zip ->
            fun text(name: String) = zip.getInputStream(zip.getEntry(name)).bufferedReader().readText()
            assertFalse(text("summary.txt").contains("private"))
            assertFalse(text("summary.txt").contains("secret"))
            assertEquals("warn dns timeout\n[REDACTED]\n[REDACTED]", text("runtime-logs.txt"))
        }
    }

    @Test fun desktopDismissalAndProcessListsAreScoped() {
        val item = DesktopAnnouncement(id = "one", updatedAt = "now")
        assertNotEquals(item.dismissKey("https://a"), item.dismissKey("https://b"))
        assertNotEquals(item.dismissKey("https://a"), item.copy(updatedAt = "later").dismissKey("https://a"))
        val settings = DesktopSettings(allowProcesses = listOf(" foo.exe ", "foo.exe", "../bad", ""), disallowProcesses = listOf("bar.exe"))
        assertEquals(listOf("foo.exe"), settings.processScope(PerAppMode.ALLOW))
        assertEquals(listOf("bar.exe"), settings.processScope(PerAppMode.DISALLOW))
    }

    @Test fun cloudPolicyChecksDigestBeforeFilesAndRetriesFailedRuntimeActivation() = runBlocking {
        val files = mapOf(
            "domestic_domains.txt" to "suffix:example.cn\n",
            "domestic_ips.txt" to "1.2.3.0/24\n",
            "ad_domains.txt" to "suffix:ad.example.org\n",
        )
        val specs = files.entries.joinToString(",") { (name, text) ->
            """{"name":"$name","url":"https://policy.example/$name","sha256":"${Hashing.sha256Hex(text)}","minEntries":1}"""
        }
        val manifest = """{"version":"2099-01-01","files":[$specs]}"""
        var digest = "bad"
        var attempts = 0
        val paths = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val name = chain.request().url.pathSegments.last()
            paths += name
            val body = if (name == "manifest") manifest else files.getValue(name)
            Response.Builder().request(chain.request()).message("test").protocol(Protocol.HTTP_1_1)
                .code(200).body(body.toResponseBody()).build()
        }.build()
        val updater = DesktopPolicyDataUpdater(tmp.root, manifestUrls = emptyList(), httpClient = client,
            cloudManifestResolver = { "https://policy.example/manifest" to digest },
            onDataApplied = { check(++attempts > 1) },
        )
        try {
            updater.initialize()
            assertTrue(updater.checkAndUpdate() is DesktopPolicyUpdateResult.Error)
            assertTrue(paths.isEmpty())
            digest = "0".repeat(64)
            assertTrue(updater.checkAndUpdate() is DesktopPolicyUpdateResult.Error)
            assertEquals(listOf("manifest"), paths)
            digest = Hashing.sha256Hex(manifest)
            assertTrue(updater.checkAndUpdate() is DesktopPolicyUpdateResult.Error)
            assertEquals(1, attempts)
            assertTrue(updater.state.value.isError)
            assertTrue(updater.checkAndUpdate() is DesktopPolicyUpdateResult.UpToDate)
            assertEquals(2, attempts)
            BundledPolicyData.clearOverride()
            updater.initialize()
            assertEquals("2099-01-01", updater.state.value.version)
        } finally {
            updater.resetToBundled()
        }
    }

    @Test fun parseWindowsProxyServerHandlesCommonFormats() {
        val bare = DesktopUpdateChecker.parseWindowsProxyServer("127.0.0.1:10809")
        assertEquals(java.net.Proxy.Type.HTTP, bare?.type())
        assertEquals(10809, (bare?.address() as java.net.InetSocketAddress).port)

        val mapPrefersHttps = DesktopUpdateChecker.parseWindowsProxyServer("http=127.0.0.1:8080;https=127.0.0.1:10809;socks=127.0.0.1:10808")
        assertEquals(java.net.Proxy.Type.HTTP, mapPrefersHttps?.type())
        assertEquals(10809, (mapPrefersHttps?.address() as java.net.InetSocketAddress).port)

        val socksOnly = DesktopUpdateChecker.parseWindowsProxyServer("socks=127.0.0.1:10808")
        assertEquals(java.net.Proxy.Type.SOCKS, socksOnly?.type())
        assertEquals(10808, (socksOnly?.address() as java.net.InetSocketAddress).port)

        val socksScheme = DesktopUpdateChecker.parseWindowsProxyServer("socks5://127.0.0.1:7891")
        assertEquals(java.net.Proxy.Type.SOCKS, socksScheme?.type())
        assertEquals(7891, (socksScheme?.address() as java.net.InetSocketAddress).port)

        val ipv6 = DesktopUpdateChecker.parseWindowsProxyServer("[::1]:7890")
        assertEquals("::1", (ipv6?.address() as java.net.InetSocketAddress).hostString)
        assertEquals(7890, (ipv6.address() as java.net.InetSocketAddress).port)

        assertNull(DesktopUpdateChecker.parseWindowsProxyServer(""))
        assertNull(DesktopUpdateChecker.parseWindowsProxyServer("not-a-proxy"))
        assertNull(DesktopUpdateChecker.parseWindowsProxyServer("127.0.0.1:99999"))

        val local = DesktopUpdateChecker.resolveEffectiveProxy(7890)
        assertEquals(java.net.Proxy.Type.HTTP, local?.type())
        assertEquals(7890, (local?.address() as java.net.InetSocketAddress).port)
    }
}
