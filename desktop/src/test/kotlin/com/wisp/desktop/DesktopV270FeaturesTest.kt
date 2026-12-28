package com.wisp.desktop

import com.wisp.desktop.cloud.DesktopCloudConfig
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.runtime.DesktopDiagnosticsExporter
import com.wisp.desktop.runtime.DesktopPolicyDataUpdater
import com.wisp.desktop.runtime.DesktopUpdateChecker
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
            assertTrue(summary.contains("appVersion=2.7.0"))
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
}
