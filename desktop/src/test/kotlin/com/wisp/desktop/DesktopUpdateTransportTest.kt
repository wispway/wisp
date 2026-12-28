package com.wisp.desktop

import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.DesktopUpdateHttp
import com.wisp.desktop.runtime.DesktopUpdateInfo
import com.wisp.desktop.runtime.SystemProxySnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Proxy
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException

class DesktopUpdateTransportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val checker = DesktopUpdateChecker
    private val payload = "test installer"
    private val hash = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray()).joinToString("") { "%02x".format(it) }
    private val info = DesktopUpdateInfo("3", "", "https://release.test/setup.exe", hash, isNewer = true)

    private fun Interceptor.Chain.reply(body: ResponseBody = payload.toResponseBody(), redirect: String? = null) =
        Response.Builder().request(request()).protocol(Protocol.HTTP_1_1).message("test").body(body)
            .code(if (redirect == null) 200 else 302).apply { if (redirect != null) header("Location", redirect) }.build()

    @Test fun deeplySegmentedVersionDoesNotOverflowTheUpdateCheck() {
        val version = "3.".repeat(10000) + "1"
        assertTrue(checker.compareSemver(version, "2.7.1") > 0)
    }

    @Test fun windowsProxySelectionRespectsHttpsRulesAndExclusions() {
        listOf("http=localhost:1111", "https://proxy.test:443", "user@proxy:8080", "a:80:90", "proxy:1/path", "proxy:0")
            .forEach { assertNull(it, checker.parseWindowsProxyServer(it)) }
        assertFalse(checker.isSafeHttpsUrl("https://example.org:65536/setup.exe"))
        assertFalse(checker.isSafeHttpsUrl("https://example.org:0/setup.exe"))
        val routes = mutableListOf<Proxy?>()
        val transport = DesktopUpdateHttp(OkHttpClient(), null) {
            SystemProxySnapshot(1, "http=a:80 https=b:81", "<local>;*.corp.test;secure.test:444;10.*")
        }
        for (host in listOf("localhost", "127.0.0.2", "[::1]", "intranet", "a.corp.test", "secure.test:444", "10.1.2.3", "secure.test")) {
            routes += transport.proxyFor(Request.Builder().url("https://$host/").build().url)
        }
        assertEquals(List(7) { Proxy.NO_PROXY }, routes.dropLast(1))
        assertEquals(81, (routes.last()!!.address() as InetSocketAddress).port)
    }

    @Test fun loopbackMetadataIsDirectAndCannotRedirectOffHost() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor {
            assertEquals("127.0.0.1", it.request().url.host)
            it.reply(redirect = "http://remote.test/")
        }.build()
        val transport = DesktopUpdateHttp(client, 7890) { error("unexpected registry access") }
        val request = Request.Builder().url("http://127.0.0.1/latest").build()
        assertEquals(Proxy.NO_PROXY, transport.proxyFor(request.url))
        assertTrue(runCatching { transport.get(request) { Unit } }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun redirectsAreValidatedForChecksumsAndInstallersBeforeAnotherRequest() = runBlocking {
        for (location in listOf("http://cdn.test/file", "https://user@cdn.test/file", "https://cdn.test/file")) {
            var requests = 0
            var manifest = true
            val client = OkHttpClient.Builder().addInterceptor {
                requests++
                if (it.request().url.host != "cdn.test") it.reply(redirect = location)
                else it.reply(if (requests == 2 && manifest) hash.toResponseBody() else payload.toResponseBody())
            }.build()
            val withManifest = info.copy(sha256 = null, sha256AssetUrl = "https://release.test/sums")
            val valid = location == "https://cdn.test/file"
            assertEquals(valid, checker.downloadAndVerifyInstaller(withManifest, tmp.root, client, 7890).isSuccess)
            assertEquals(if (valid) 4 else 1, requests)
            requests = 0
            manifest = false
            assertEquals(valid, checker.downloadAndVerifyInstaller(info, tmp.root, client, 7890).isSuccess)
        }
    }

    @Test fun tlsProtocolAndLocalFailuresDoNotTriggerDirectRequests() = runBlocking {
        for (error in listOf(SSLHandshakeException("tls"), IOException("wrapped", SSLHandshakeException("tls")), ProtocolException("bad"))) {
            var attempts = 0
            val client = OkHttpClient.Builder().addInterceptor { attempts++; throw error }.build()
            assertTrue(checker.downloadAndVerifyInstaller(info, tmp.root, client, 7890).isFailure)
            assertEquals(1, attempts)
        }
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { requests++; it.reply("a".repeat(40000).toResponseBody()) }.build()
        val result = checker.downloadAndVerifyInstaller(info, tmp.root, client, 7890) { if (it > 0) throw IOException("local") }
        assertEquals("local", result.exceptionOrNull()?.message)
        assertEquals(1, requests)
        assertTrue(tmp.root.listFiles()!!.isEmpty())
    }

    @Test fun partialReadRetriesOnceWithFreshFileDigestAndProgress() = runBlocking {
        var attempts = 0
        val progress = mutableListOf<Float>()
        val client = OkHttpClient.Builder().addInterceptor {
            if (++attempts == 1) it.reply(object : ResponseBody() {
                override fun contentType() = null
                override fun contentLength() = 100L
                override fun source() = object : Source {
                    var first = true
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (!first) throw IOException("proxy disconnected")
                        first = false
                        sink.write(ByteArray(50))
                        return 50L
                    }
                    override fun timeout() = Timeout.NONE
                    override fun close() = Unit
                }.buffer()
            }) else it.reply()
        }.build()
        val update = info.copy(assetName = "../" + "x".repeat(300) + ".exe")
        val file = checker.downloadAndVerifyInstaller(update, tmp.root, client, 7890, progress::add).getOrThrow()
        assertEquals(2, attempts)
        assertEquals(listOf(-1f, .5f, -1f, 1f), progress)
        assertEquals(payload, file.readText())
        assertEquals("exe", file.extension)
        assertEquals(file, tmp.root.listFiles()!!.single())
        progress.clear()
        assertTrue(checker.downloadAndVerifyInstaller(info.copy(sha256 = "0".repeat(64)), tmp.root, client, 7890, progress::add).isFailure)
        assertFalse(1f in progress)
        assertEquals(3, attempts)
    }

    @Test fun cancellationAbortsBlockedRequestWithoutRetryOrPublication() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var attempts = 0
        var aborted = false
        val client = OkHttpClient.Builder().addInterceptor {
            attempts++
            entered.complete(Unit)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!it.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            aborted = it.call().isCanceled()
            throw IOException("stopped")
        }.build()
        val job = launch { checker.downloadAndVerifyInstaller(info, tmp.root, client, 7890) }
        withTimeout(2000) { entered.await(); job.cancelAndJoin() }
        assertTrue(aborted)
        assertEquals(1, attempts)
        assertTrue(tmp.root.listFiles()!!.isEmpty())
        val failure = runCatching { checker.downloadAndVerifyInstaller(info, tmp.root, client) { throw CancellationException() } }
        assertTrue(failure.exceptionOrNull() is CancellationException)
    }
}
