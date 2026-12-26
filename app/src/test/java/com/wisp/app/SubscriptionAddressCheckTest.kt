package com.wisp.app

import com.wisp.app.data.SubFetchException
import com.wisp.app.data.WispHttp
import com.wisp.app.data.withDirectFallback
import com.wisp.app.service.policyCheckDelay
import com.wisp.core.model.Codes
import kotlinx.coroutines.CancellationException
import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class SubscriptionAddressCheckTest {
    private fun startServer(handler: (path: String) -> Pair<Int, String>): Pair<ServerSocket, List<String>> {
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val paths = Collections.synchronizedList(mutableListOf<String>())
        thread(isDaemon = true, name = "test-http") {
            while (!ss.isClosed) {
                try {
                    val client = ss.accept()
                    thread(isDaemon = true) {
                        client.use {
                            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                            val requestLine = reader.readLine() ?: return@thread
                            paths += requestLine
                            var line: String?
                            var userAgent = ""
                            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                                if (line!!.startsWith("User-Agent:", ignoreCase = true)) userAgent = line!!.substringAfter(':').trim()
                            }
                            val path = requestLine.split(' ')[1].substringBefore('?')
                            val (code, body) = handler(path)
                            val reason = when (code) { 200 -> "OK"; else -> "Forbidden" }
                            val bytes = body.toByteArray(Charsets.UTF_8)
                            val head = "HTTP/1.1 $code $reason\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                            client.getOutputStream().write(head.toByteArray(Charsets.UTF_8))
                            if (bytes.isNotEmpty()) client.getOutputStream().write(bytes)
                            client.getOutputStream().flush()
                            if (userAgent.isNotEmpty()) paths += "UA:$userAgent"
                        }
                    }
                } catch (_: Throwable) {
                    break
                }
            }
        }
        return ss to paths
    }

    @Test
    fun checkUsesHttpConstraintsAndNeverLeaksUrlOrQuery() = runBlocking {
        val (server, paths) = startServer { path ->
            if (path == "/sub-ok") 200 to "hello" else 403 to ""
        }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val http = WispHttp()
            val secretUrl = "$base/sub-ok?token=supersecret123"
            assertNull(http.checkSubscriptionAddress(secretUrl))
            val ua = paths.first { it.startsWith("UA:") }
            assertEquals("UA:Wisp/${BuildConfig.VERSION_NAME}", ua)

            val failReason = http.checkSubscriptionAddress("$base/sub-403?token=supersecret123")
            assertEquals("订阅服务器返回 HTTP 403", failReason)
            assertFalse(failReason!!.contains("supersecret123"))
            assertFalse(failReason.contains("127.0.0.1"))

            assertEquals("订阅地址无效", http.checkSubscriptionAddress("ss://not-a-url"))
            assertEquals("订阅地址无效", http.checkSubscriptionAddress("http://"))
        } finally {
            server.close()
        }
    }

    @Test
    fun onlyTransportOrTransientStatusCanRetryDirect() = runBlocking {
        for (error in listOf(
            SubFetchException(Codes.E_SUB_005, "invalid"),
            SubFetchException(Codes.E_SUB_003, "oversized", 200),
            SubFetchException(Codes.E_SUB_EXPIRED, "expired", 403),
            SubFetchException(Codes.E_SUB_EXHAUSTED, "quota", 503),
            SubFetchException(Codes.E_SUB_AUTH, "notice", 403, announce = "account notice"),
            SubFetchException(Codes.E_SUB_AUTH, "account", 403, bodySample = """{"message":"provider notice"}"""),
            SubFetchException(Codes.E_SUB_002, "provider", 503, bodySample = """{"error":"account suspended"}"""),
            SubFetchException(Codes.E_SUB_AUTH, "not found", 404),
            SubFetchException(Codes.E_SUB_002, "rate limit", 429),
            SSLException("tls"), CancellationException("stopped"),
        )) {
            val paths = mutableListOf<Boolean>()
            val result = runCatching { withDirectFallback(true) { via -> paths += via; throw error } }
            assertEquals(error, result.exceptionOrNull())
            assertEquals(listOf(true), paths)
        }
        for (error in listOf(
            IOException("offline"), SubFetchException("", "blocked", 403), SubFetchException("", "retry", 503),
            SubFetchException("", "blocked", 403, bodySample = "403 Forbidden"),
            SubFetchException("", "retry", 502, bodySample = "Bad Gateway"),
        )) {
            val paths = mutableListOf<Boolean>()
            val result = withDirectFallback(true) { via ->
                paths += via
                if (via) throw error
                "ok"
            }
            assertEquals("ok", result)
            assertEquals(listOf(true, false), paths)
        }
        val reply = SubFetchException(Codes.E_SUB_002, "server unavailable", 502)
        val result = runCatching { withDirectFallback(true) { if (it) throw reply else throw IOException() } }
        assertEquals(reply, result.exceptionOrNull())
        assertFalse(WispHttp.isLoopbackUrl("https://127.gw.demo.test/sub"))
        assertTrue(WispHttp.isLoopbackUrl("https://127.0.0.5/sub"))
        assertTrue(WispHttp.isLoopbackUrl("https://[0:0:0:0:0:0:0:1]/sub"))
    }

    @Test fun policyCheckUsesLastSuccessAndHandlesClockRollback() {
        val day = 86_400_000L
        assertEquals(0L, policyCheckDelay(day, 0L))
        assertEquals(0L, policyCheckDelay(day, 2 * day))
        assertEquals(5 * day, policyCheckDelay(3 * day, day))
        assertEquals(0L, policyCheckDelay(8 * day, day))
    }

    @Test
    fun unreachableLocalPortReturnsReasonWithoutAddress() = runBlocking {
        val probe = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = probe.localPort
        probe.close()
        val reason = WispHttp().checkSubscriptionAddress("http://127.0.0.1:$port/secret-path?token=abc")
        assertTrue(reason != null)
        assertFalse(reason!!.contains("abc"))
        assertFalse(reason.contains("/secret-path"))
        assertEquals("无法连接订阅服务器", reason)
    }
}
