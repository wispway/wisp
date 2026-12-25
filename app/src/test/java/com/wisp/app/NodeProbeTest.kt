package com.wisp.app

import com.wisp.app.data.NodeProbe
import com.wisp.app.data.ProbeEndpoint
import com.wisp.app.data.ProbeHttpResponse
import com.wisp.app.data.ProbeOutcome
import com.wisp.app.data.ProbeTransport
import com.wisp.app.data.TestTarget
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NodeProbeTest {
    private lateinit var http: ServerSocket
    private lateinit var socks: ServerSocket
    private val hits = ConcurrentHashMap<String, AtomicInteger>()
    private val hostHeaders = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val connectedHosts = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val password = "probe-secret"

    private fun hitCount(path: String) = hits[path]?.get() ?: 0

    @Before fun setUp() {
        http = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true, name = "http-test") {
            while (!http.isClosed) {
                val client = runCatching { http.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { handleHttp(client) }
            }
        }
        socks = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true, name = "socks-test") {
            while (!socks.isClosed) {
                val client = runCatching { socks.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { handleSocks(client) }
            }
        }
    }

    @After fun tearDown() {
        runCatching { socks.close() }
        runCatching { http.close() }
    }

    private fun transport(expectPassword: String = password): ProbeTransport = object : ProbeTransport {
        override suspend fun <T> withNode(nodeId: String, block: suspend (ProbeEndpoint) -> T): T =
            block(ProbeEndpoint(socks.localPort, "wisp-probe", expectPassword))
    }

    private fun url(path: String) = "http://127.0.0.1:${http.localPort}$path"

    @Test fun hostMappingChangesOnlySocketDestinationForDirectAndProxy() = runBlocking {
        val probe = NodeProbe(transport())
        val host = "local.invalid:${http.localPort}"
        val url = "http://$host/ok"
        assertTrue(probe.fetchDirect(url, connectIp = "127.0.0.1") is ProbeOutcome.Ok)
        assertTrue(probe.fetch("n1", url, connectIp = "127.0.0.1") is ProbeOutcome.Ok)
        assertEquals(listOf("127.0.0.1"), connectedHosts)
        assertEquals(listOf(host, host), hostHeaders)
        assertTrue(probe.fetchDirect(url, connectIp = "localhost") is ProbeOutcome.Failed)
        assertEquals(2, hitCount("/ok"))
    }

    @Test fun validFirstSourceReturnsOnlyItsElapsedTimeAndSkipsBackup() = runBlocking {
        val probe = NodeProbe(transport())
        val targets = listOf(TestTarget(url("/ok")), TestTarget(url("/portal")))
        val delay = probe.testNode("n1", targets)
        assertNotNull(delay)
        assertTrue(delay!! > 0)
        assertEquals(1, hitCount("/ok"))
        assertEquals(0, hitCount("/portal"))
        assertTrue(connectedHosts.contains("127.0.0.1"))
        val outcome = probe.fetch("n1", url("/ok"))
        assertTrue(outcome is ProbeOutcome.Ok)
        assertEquals(204, (outcome as ProbeOutcome.Ok).response.status)
        assertTrue(outcome.response.body.isEmpty())
    }

    @Test fun primaryFailureFallsBackAndDoesNotIncludeFailedElapsedTime() = runBlocking {
        val probe = NodeProbe(transport())
        val targets = listOf(TestTarget(url("/slowportal")), TestTarget(url("/ok")))
        val delay = probe.testNode("n1", targets)
        assertNotNull(delay)
        assertEquals(1, hitCount("/slowportal"))
        assertEquals(1, hitCount("/ok"))
        // The failing first attempt took ~400ms; only the successful backup attempt is reported.
        assertTrue("failed attempt time must not be accumulated: $delay", delay!! < 300)
    }

    @Test fun bothSourcesInvalidFail() = runBlocking {
        val probe = NodeProbe(transport())
        val delay = probe.testNode("n1", listOf(TestTarget(url("/portal")), TestTarget(url("/ok"), expectedStatus = 200)))
        assertNull(delay)
        assertEquals(1, hitCount("/portal"))
        assertEquals(1, hitCount("/ok"))
    }

    @Test fun authenticationFailureIsReportedAsFailure() = runBlocking {
        val probe = NodeProbe(transport(expectPassword = "wrong-password"))
        assertNull(probe.testNode("n1", listOf(TestTarget(url("/ok")))))
        assertEquals(0, hitCount("/ok"))
        val outcome = probe.fetch("n1", url("/ok"))
        assertTrue(outcome is ProbeOutcome.Failed)
    }

    @Test fun timeoutFailsWithoutReusingAnything() = runBlocking {
        val probe = NodeProbe(transport())
        val started = System.currentTimeMillis()
        val delay = probe.testNode("n1", listOf(TestTarget(url("/slowok"))), timeoutMs = 150L)
        val elapsed = System.currentTimeMillis() - started
        assertNull(delay)
        assertTrue("timeout should return promptly, took $elapsed ms", elapsed < 2_000)
    }

    @Test fun targetValidationRequiresExpectedStatusAndEmptyBody() {
        val empty204 = ProbeHttpResponse(204, emptyMap(), "", 1)
        val body204 = ProbeHttpResponse(204, emptyMap(), "x", 1)
        val portal200 = ProbeHttpResponse(200, emptyMap(), "", 1)
        assertTrue(TestTarget("https://a").accepts(empty204))
        assertFalse(TestTarget("https://a").accepts(body204))
        assertFalse(TestTarget("https://a").accepts(portal200))
        assertTrue(
            TestTarget("https://a", expectedStatus = 200, expectEmptyBody = false)
                .accepts(ProbeHttpResponse(200, emptyMap(), "ok", 1)),
        )
    }

    private fun handleHttp(client: Socket) {
        runCatching {
            client.soTimeout = 6_000
            val input = BufferedInputStream(client.getInputStream())
            val requestLine = readLine(input) ?: return
            var line: String
            while (true) {
                line = readLine(input) ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Host: ")) hostHeaders += line.substringAfter("Host: ")
            }
            val path = requestLine.split(' ').getOrNull(1) ?: "/"
            hits.computeIfAbsent(path) { AtomicInteger() }.incrementAndGet()
            val out = client.getOutputStream()
            when (path) {
                "/bad204" -> out.write("HTTP/1.1 204 No Content\r\nContent-Length: 3\r\n\r\nbad".toByteArray())
                "/chunks" -> out.write(("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n" +
                    "2\r\nip\r\n4;ext=y\r\n=203\r\n8\r\n.0.113.7\r\n0\r\n\r\n").toByteArray())
                "/stall" -> Thread.sleep(4_000)
                "/slowportal" -> {
                    Thread.sleep(400)
                    val body = "<html>login</html>"
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray())
                }
                "/portal" -> {
                    val body = "<html>login</html>"
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray())
                }
                "/slowok" -> {
                    Thread.sleep(600)
                    out.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                }
                else -> out.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
            }
            out.flush()
            runCatching { client.close() }
        }
        runCatching { client.close() }
    }

    private fun handleSocks(client: Socket) {
        try {
            client.soTimeout = 5_000
            val input = BufferedInputStream(client.getInputStream())
            val out = client.getOutputStream()
            val hello = readN(input, 2)
            if (hello[0] != 5.toByte()) return
            val methods = readN(input, hello[1].toInt() and 0xFF)
            if (2 !in methods.map { it.toInt() and 0xFF }) {
                out.write(byteArrayOf(5, 0xFF.toByte()))
                out.flush()
                return
            }
            out.write(byteArrayOf(5, 2))
            out.flush()
            val authHead = readN(input, 2)
            val user = String(readN(input, authHead[1].toInt() and 0xFF), Charsets.UTF_8)
            val passLen = readN(input, 1)[0].toInt() and 0xFF
            val pass = String(readN(input, passLen), Charsets.UTF_8)
            if (authHead[0] != 1.toByte() || user != "wisp-probe" || pass != password) {
                out.write(byteArrayOf(1, 1))
                out.flush()
                return
            }
            out.write(byteArrayOf(1, 0))
            out.flush()
            val req = readN(input, 4)
            if (req[0] != 5.toByte() || req[1] != 1.toByte()) return
            val host = when (req[3].toInt() and 0xFF) {
                1 -> {
                    val b = readN(input, 4)
                    "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}.${b[3].toInt() and 0xFF}"
                }
                3 -> String(readN(input, readN(input, 1)[0].toInt() and 0xFF), Charsets.UTF_8)
                4 -> String(readN(input, 16), Charsets.US_ASCII)
                else -> return
            }
            val pb = readN(input, 2)
            val port = ((pb[0].toInt() and 0xFF) shl 8) or (pb[1].toInt() and 0xFF)
            connectedHosts += host
            val upstream = Socket()
            try {
                upstream.connect(InetSocketAddress(host, port), 3_000)
            } catch (_: Exception) {
                out.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0))
                out.flush()
                return
            }
            out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0))
            out.flush()
            val t = thread(isDaemon = true) {
                runCatching {
                    val u = upstream.getOutputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        u.write(buf, 0, n)
                        u.flush()
                    }
                    runCatching { upstream.shutdownOutput() }
                }
            }
            runCatching {
                val u = BufferedInputStream(upstream.getInputStream())
                val buf = ByteArray(8192)
                while (true) {
                    val n = u.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    out.flush()
                }
            }
            runCatching { client.close() }
            runCatching { upstream.close() }
            t.join(500)
        } catch (_: Exception) {
            runCatching { client.close() }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.endsWith("\r")) sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
            if (sb.length > 16_384) return null
        }
    }

    private fun readN(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) throw IllegalStateException("eof")
            off += r
        }
        return buf
    }

    @Test fun invalid204FallsBackAndChunkedExitResponsesAreDecodedWithinLimit() = runBlocking {
        val probe = NodeProbe(transport())
        assertNotNull(probe.testNode("n1", listOf(TestTarget(url("/bad204")), TestTarget(url("/ok")))))
        assertEquals(1, hitCount("/ok"))
        assertEquals("ip=203.0.113.7", (probe.fetch("n1", url("/chunks")) as ProbeOutcome.Ok).response.body)
        assertEquals("ip=203.", (probe.fetchDirect(url("/chunks"), maxBodyBytes = 7) as ProbeOutcome.Ok).response.body)
    }

    @Test fun cancelClosesStalledSocketWithoutWaitingForTimeoutOrCallingBackup() = runBlocking {
        val probe = NodeProbe(transport())
        val job = launch { probe.testNode("n1", listOf(TestTarget(url("/stall")), TestTarget(url("/ok")))) }
        withTimeout(2_000L) { while (hitCount("/stall") == 0) delay(10) }
        withTimeout(1_500L) { job.cancelAndJoin() }
        assertEquals(0, hitCount("/ok"))
    }
}
