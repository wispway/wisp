package com.wisp.app

import com.wisp.app.data.WispHttp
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
