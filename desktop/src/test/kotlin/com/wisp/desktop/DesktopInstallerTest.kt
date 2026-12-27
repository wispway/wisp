package com.wisp.desktop

import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.DesktopUpdateInfo
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class DesktopInstallerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val checker = DesktopUpdateChecker
    private val content = "installer fixture"
    private val hash = MessageDigest.getInstance("SHA-256").digest(content.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test fun releaseSourcesKeepTheInstallerPairedWithItsOwnChecksum() {
        val github = checker.parseGitHubRelease("""{"tag_name":"v3","assets":[
            {"name":"android.apk.sha256","browser_download_url":"https://example.org/android"},
            {"name":"Wisp.msi","browser_download_url":"https://example.org/setup"},
            {"name":"SHA256SUMS.txt","browser_download_url":"https://example.org/sums"}]}""", "2")
        assertEquals("https://example.org/sums", github.sha256AssetUrl)
        val server = checker.parseServerRelease("""{"versionName":"3","assets":[
            {"name":"portable.zip","downloadUrl":"https://example.org/archive"},
            {"name":"Wisp.msi","downloadUrl":"https://example.org/asset/2","sha256":"$hash"}]}""", "2")
        assertEquals("Wisp.msi", server.assetName)
        assertTrue(checker.canInstall(server))
        assertFalse(checker.canInstall(server.copy(sha256 = "z".repeat(64))))
        assertFalse(checker.canInstall(server.copy(sha256 = null)))
    }

    @Test fun installerOnlyPublishesAfterMatchingTheSelectedFile() = runBlocking {
        var manifest = "$hash  android.apk"
        var status = 200
        var installerRequests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val sums = chain.request().url.encodedPath == "/sums"
            if (!sums) installerRequests++
            Response.Builder().request(chain.request()).message("test").protocol(Protocol.HTTP_1_1)
                .code(if (sums) status else 200).body((if (sums) manifest else content).toResponseBody()).build()
        }.build()
        val info = DesktopUpdateInfo("3", "", "https://example.org/Wisp.msi", isNewer = true)
        val withSums = info.copy(sha256AssetUrl = "https://example.org/sums")
        suspend fun fetch(update: DesktopUpdateInfo) = checker.downloadAndVerifyInstaller(update, tmp.root, client)
        assertTrue(fetch(info).isFailure)
        assertTrue(fetch(withSums).isFailure)
        status = 503
        manifest = "$hash  Wisp.msi"
        assertTrue(fetch(withSums).isFailure)
        assertEquals(0, installerRequests)
        status = 200
        assertTrue(fetch(info.copy(sha256 = "0".repeat(64))).isFailure)
        assertTrue(tmp.root.listFiles()!!.isEmpty())
        val file = fetch(withSums).getOrThrow()
        assertEquals(content, file.readText())
        assertEquals("msi", file.extension)
        assertEquals(1, tmp.root.listFiles()!!.size)
    }
}
