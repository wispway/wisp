package com.wisp.desktop

import com.wisp.desktop.cloud.DesktopCloudConfig
import com.wisp.desktop.cloud.DesktopCloudResult
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.data.DesktopAccountStore
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.runtime.DesktopUpdateHttp
import com.wisp.desktop.runtime.SystemProxySnapshot
import com.wisp.desktop.runtime.pickFailoverCandidate
import com.wisp.desktop.ui.components.DesktopAvatarCache
import com.wisp.desktop.ui.components.encodeQrMatrix
import com.wisp.desktop.ui.dialogs.classifyClipboardImport
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import javax.imageio.ImageIO

class DesktopV280FeaturesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun samplePngBytes(): ByteArray {
        val img = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
        img.setRGB(0, 0, 0xFF0A7AFF.toInt())
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "png", out)
        return out.toByteArray()
    }

    @Test fun avatarCacheUsesProxyAndPersistsToDiskForOfflineReuse() = runBlocking {
        val url = "https://lh3.googleusercontent.com/a/test-avatar-v280"
        val png = samplePngBytes()
        val avatarsDir = tmp.newFolder("avatars")
        DesktopAvatarCache.clearMemoryForTests()

        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            requests++
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(png.toResponseBody("image/png".toMediaType()))
                .build()
        }).build()

        val first = DesktopAvatarCache.load(
            url = url,
            localMixedPort = 7890,
            avatarsDir = avatarsDir,
            baseClient = client,
            systemProxy = { null },
        )
        assertNotNull(first)
        assertEquals(1, requests)
        assertTrue(DesktopAvatarCache.diskFileFor(avatarsDir, url).isFile)

        // Simulate cold restart (empty memory cache + offline network): disk cache still succeeds!
        DesktopAvatarCache.clearMemoryForTests()
        val offlineClient = OkHttpClient.Builder().addInterceptor(Interceptor {
            throw IOException("offline")
        }).build()
        val second = DesktopAvatarCache.load(
            url = url,
            localMixedPort = null,
            avatarsDir = avatarsDir,
            baseClient = offlineClient,
            systemProxy = { null },
        )
        assertNotNull(second)
        assertEquals(16, second!!.width)
    }

    @Test fun nonIdempotentPostRetriesOnlyOnPreConnectFailure() = runBlocking {
        var timeoutAttempts = 0
        val timeoutClient = OkHttpClient.Builder().addInterceptor {
            timeoutAttempts++
            throw SocketTimeoutException("read timed out")
        }.build()
        val timeoutHttp = DesktopUpdateHttp(timeoutClient, 7890) { SystemProxySnapshot(1, "127.0.0.1:10808", null) }
        val postReq = Request.Builder()
            .url("https://wisp.papicure.de/v1/sync/state")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        assertTrue(runCatching { timeoutHttp.execute(postReq, allowRedirects = false) { it.code } }.isFailure)
        assertEquals(1, timeoutAttempts)

        var connectAttempts = 0
        val connectClient = OkHttpClient.Builder().addInterceptor { chain ->
            connectAttempts++
            if (connectAttempts == 1) throw ConnectException("proxy refused")
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("ok".toResponseBody())
                .build()
        }.build()
        val connectHttp = DesktopUpdateHttp(connectClient, 7890) { null }
        val code = connectHttp.execute(postReq, allowRedirects = false) { it.code }
        assertEquals(200, code)
        assertEquals(2, connectAttempts)
    }

    @Test fun failoverSelectsLowestPositiveLatencyExcludingCurrent() {
        val members = listOf("n1", "n2", "n3", "n4")
        val delays = mapOf("n1" to 50, "n2" to -1, "n3" to 210, "n4" to 88)
        assertEquals("n4", pickFailoverCandidate("n1", members, delays))
        assertNull(pickFailoverCandidate("n1", members, mapOf("n2" to -1, "n3" to 0)))
    }

    @Test fun clipboardSmartImportClassifiesSingleBatchAndRawConfigs() {
        val single = classifyClipboardImport("https://example.com/sub?token=abc")
        assertNotNull(single)
        assertEquals(0, single!!.tab)

        val batch = classifyClipboardImport("主力 | https://a.example.com/sub\nhttps://b.example.com/sub")
        assertNotNull(batch)
        assertEquals(1, batch!!.tab)

        val link = classifyClipboardImport("vless://11111111-2222-3333-4444-555555555555@example.com:443?security=tls#HK")
        assertNotNull(link)
        assertEquals(2, link!!.tab)

        val yaml = classifyClipboardImport("proxies:\n  - name: HK\n    type: ss")
        assertNotNull(yaml)
        assertEquals(2, yaml!!.tab)

        assertNull(classifyClipboardImport("just some random notes"))
    }

    @Test fun qrCodeMatrixEncodesShareLinkCleanly() {
        val matrix = encodeQrMatrix("vless://11111111-2222-3333-4444-555555555555@example.com:443#HK")
        assertNotNull(matrix)
        assertTrue(matrix!!.width >= 21)
        assertTrue(matrix.height >= 21)
        assertNull(encodeQrMatrix("   "))
    }

    @Test fun oauthAccountCanSetInitialPasswordAndPersistsProviders() = runBlocking {
        var receivedCurrentPw: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/auth/oauth/exchange") { ex ->
            val body = """{"accountId":"usr_oauth1","username":"octo","email":"octo@example.com","token":"tok_1","refreshToken":"ref_1","hasPassword":false,"oauthProviders":["github","google"]}"""
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.createContext("/v1/auth/change-password") { ex ->
            val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            receivedCurrentPw = Regex(""""currentPassword"\s*:\s*"([^"]*)"""").find(raw)?.groupValues?.get(1)
            val body = """{"ok":true}"""
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val paths = DesktopPaths(tmp.newFolder("wisp-oauth-test"))
            val accountStore = DesktopAccountStore(paths).apply { initialize() }
            val policyStore = DesktopPolicyStore(paths).apply { initialize() }
            val cloud = DesktopCloudService(
                accountStore = accountStore,
                policyStore = policyStore,
                config = DesktopCloudConfig(officialBaseUrl = baseUrl),
                systemProxyProvider = { null },
            )

            val res = cloud.exchangeOAuthCode("code_1", "verifier_1", "http://127.0.0.1:9999/cb")
            assertTrue(res is DesktopCloudResult.Success)
            val sess = accountStore.current().session!!
            assertFalse(sess.hasPassword)
            assertEquals(listOf("github", "google"), sess.oauthProviders)

            val pwRes = cloud.changePassword("", "NewStrongPass2026!")
            assertTrue(pwRes is DesktopCloudResult.Success)
            assertEquals("", receivedCurrentPw)
            assertTrue(accountStore.current().session!!.hasPassword)
        } finally {
            server.stop(0)
        }
    }
}
