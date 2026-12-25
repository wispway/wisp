package com.wisp.app.data

import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.policy.parseIpAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/** Loopback SOCKS5 endpoint of one hidden kernel probe slot. */
data class ProbeEndpoint(val port: Int, val username: String, val password: String)

/** Abstraction over the kernel's loopback probe listeners (implemented by corebridge). */
interface ProbeTransport {
    /** Selects [nodeId] on a free probe slot, opens the loopback SOCKS tunnel and releases it afterwards. */
    suspend fun <T> withNode(nodeId: String, block: suspend (ProbeEndpoint) -> T): T
}

data class ProbeHttpResponse(
    val status: Int,
    val headers: Map<String, String>,
    val body: String,
    /** Time spent from the first SOCKS byte on the request through the response headers. */
    val elapsedMs: Long,
)

sealed interface ProbeOutcome {
    data class Ok(val response: ProbeHttpResponse) : ProbeOutcome
    data class Failed(val reason: String) : ProbeOutcome
}

/** One built-in test target. The response is validated; any non-matching response is a failure. */
data class TestTarget(
    val url: String,
    val expectedStatus: Int = 204,
    val expectEmptyBody: Boolean = true,
) {
    fun accepts(response: ProbeHttpResponse): Boolean {
        if (response.status != expectedStatus) return false
        if (expectEmptyBody && response.body.isNotEmpty()) return false
        return true
    }
}

/** Minimal latency test surface consumed by [SpeedTester]. */
interface NodeProbeClient {
    suspend fun testNode(nodeId: String, targets: List<TestTarget>, timeoutMs: Long = 5_000L): Int?
}

/**
 * Real HTTP requests through one specific kernel outbound (CONTRACT §10 A).
 * The request is sent through a loopback SOCKS5 listener of the running kernel, so the
 * tested node really carries it, the user's selection is untouched and no business traffic
 * of other apps is rerouted.
 */
class NodeProbe(
    private val transport: ProbeTransport,
    private val defaultTimeoutMs: Long = 5_000L,
) : NodeProbeClient {
    suspend fun fetch(
        nodeId: String,
        url: String,
        timeoutMs: Long = defaultTimeoutMs,
        method: String = "GET",
        maxBodyBytes: Int = 65_536,
        headers: Map<String, String> = emptyMap(),
        connectIp: String? = null,
    ): ProbeOutcome = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        try {
            withTimeoutOrNull(timeoutMs) {
                transport.withNode(nodeId) { endpoint ->
                    val elapsedStart = System.nanoTime()
                    withProbeSocket { raw ->
                        raw.connect(InetSocketAddress("127.0.0.1", endpoint.port), 2_000)
                        raw.soTimeout = timeoutMs.toInt().coerceIn(200, Int.MAX_VALUE)
                        socks5Connect(raw, endpoint, resolveHostPort(url, connectIp), timeoutMs)
                        val response = execute(raw, url, method, timeoutMs, maxBodyBytes, headers)
                        val elapsed = (System.nanoTime() - elapsedStart) / 1_000_000L
                        ProbeOutcome.Ok(response.copy(elapsedMs = elapsed))
                    }
                }
            } ?: ProbeOutcome.Failed("超时")
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            val elapsed = ((System.nanoTime() - started) / 1_000_000L).toInt()
            ProbeOutcome.Failed(if (elapsed >= timeoutMs) "超时" else (t.message ?: "连接失败"))
        }
    }

    /**
     * Direct HTTP request from the app itself (Wisp is excluded from the VPN). Used only by
     * user-initiated diagnostics to check local connectivity without involving any proxy node.
     */
    suspend fun fetchDirect(
        url: String,
        timeoutMs: Long = defaultTimeoutMs,
        method: String = "GET",
        maxBodyBytes: Int = 65_536,
        headers: Map<String, String> = emptyMap(),
        connectIp: String? = null,
    ): ProbeOutcome = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        try {
            withTimeoutOrNull(timeoutMs) {
                val hostPort = resolveHostPort(url, connectIp)
                val elapsedStart = System.nanoTime()
                withProbeSocket { raw ->
                    raw.connect(InetSocketAddress(hostPort.host, hostPort.port), 2_000)
                    raw.soTimeout = timeoutMs.toInt().coerceIn(200, Int.MAX_VALUE)
                    val response = execute(raw, url, method, timeoutMs, maxBodyBytes, headers)
                    val elapsed = (System.nanoTime() - elapsedStart) / 1_000_000L
                    ProbeOutcome.Ok(response.copy(elapsedMs = elapsed))
                }
            } ?: ProbeOutcome.Failed("超时")
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            val elapsed = ((System.nanoTime() - started) / 1_000_000L).toInt()
            ProbeOutcome.Failed(if (elapsed >= timeoutMs) "超时" else (t.message ?: "连接失败"))
        }
    }

    /**
     * Runs [targets] in order against one node, stopping at the first valid response.
     * Only the elapsed time of the successful attempt is returned; failed attempts are not summed.
     */
    override suspend fun testNode(nodeId: String, targets: List<TestTarget>, timeoutMs: Long): Int? {
        for (target in targets) {
            val outcome = fetch(nodeId, target.url, timeoutMs)
            if (outcome is ProbeOutcome.Ok && target.accepts(outcome.response)) {
                return outcome.response.elapsedMs.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            }
        }
        return null
    }

    // Dispatchers.IO alone cannot interrupt a blocking TLS handshake or read. Closing the
    // socket also releases the kernel slot promptly when a test or its session is cancelled.
    private suspend fun withProbeSocket(block: (Socket) -> ProbeOutcome): ProbeOutcome =
        suspendCancellableCoroutine { continuation ->
            val socket = Socket()
            continuation.invokeOnCancellation { runCatching { socket.close() } }
            continuation.resumeWith(runCatching { socket.use(block) })
        }

    private data class HostPort(val host: String, val port: Int)

    // Override only the transport destination; HTTP Host and TLS identity still come from the URL.
    private fun resolveHostPort(url: String, connectIp: String?): HostPort {
        val uri = URI(url)
        val host = uri.host ?: throw IllegalArgumentException("地址缺少主机名")
        val port = if (uri.port > 0) uri.port else if (uri.scheme == "http") 80 else 443
        val destination = if (connectIp == null) host.removeSurrounding("[", "]")
            else requireNotNull(LocalNetworkOptions.address(connectIp)) { "无效的目标 IP" }
        return HostPort(destination, port)
    }

    private fun socks5Connect(socket: Socket, endpoint: ProbeEndpoint, target: HostPort, timeoutMs: Long) {
        val out = socket.getOutputStream()
        val input = BufferedInputStream(socket.getInputStream())
        val user = endpoint.username.toByteArray(Charsets.UTF_8)
        val pass = endpoint.password.toByteArray(Charsets.UTF_8)
        // Greeting: offer only username/password authentication.
        out.write(byteArrayOf(5, 1, 2))
        out.flush()
        val greeting = readExact(input, 2)
        if (greeting[0] != 5.toByte() || greeting[1] != 2.toByte()) {
            throw IllegalStateException("本地测速端口未启用认证")
        }
        val auth = byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(pass.size.toByte()) + pass
        out.write(auth)
        out.flush()
        val authReply = readExact(input, 2)
        if (authReply[0] != 1.toByte() || authReply[1] != 0.toByte()) {
            throw IllegalStateException("本地测速端口认证失败")
        }
        val ip = LocalNetworkOptions.address(target.host)?.let(::parseIpAddress)
        val address = if (ip != null) {
            byteArrayOf(if (ip.size == 4) 1 else 4) + ip
        } else {
            val host = target.host.toByteArray(Charsets.UTF_8)
            require(host.size <= 255) { "主机名过长" }
            byteArrayOf(3, host.size.toByte()) + host
        }
        val request = byteArrayOf(5, 1, 0) + address +
            byteArrayOf(((target.port shr 8) and 0xFF).toByte(), (target.port and 0xFF).toByte())
        out.write(request)
        out.flush()
        val head = readExact(input, 4)
        if (head[0] != 5.toByte()) throw IllegalStateException("本地测速端口响应无效")
        if (head[1] != 0.toByte()) throw IllegalStateException("测速节点无法连接目标（SOCKS 状态 ${head[1].toInt() and 0xFF}）")
        val atyp = head[3].toInt() and 0xFF
        val skip = when (atyp) {
            1 -> 4 + 2
            4 -> 16 + 2
            3 -> (readExact(input, 1)[0].toInt() and 0xFF) + 2
            else -> throw IllegalStateException("本地测速端口地址族无效")
        }
        readExact(input, skip)
    }

    private fun execute(
        raw: Socket,
        url: String,
        method: String,
        timeoutMs: Long,
        maxBodyBytes: Int,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ProbeHttpResponse {
        val uri = URI(url)
        val https = uri.scheme.equals("https", ignoreCase = true)
        val authorityHost = uri.host ?: throw IllegalArgumentException("地址缺少主机名")
        val host = authorityHost.removeSurrounding("[", "]")
        val port = if (uri.port > 0) uri.port else if (https) 443 else 80
        val connection: Socket = if (https) {
            val ssl = SSLContext.getDefault().socketFactory.createSocket(raw, host, port, true) as SSLSocket
            ssl.soTimeout = timeoutMs.toInt().coerceIn(200, Int.MAX_VALUE)
            val params = ssl.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            if (!isIpLiteral(host)) {
                runCatching { params.serverNames = listOf(SNIHostName(host)) }
            }
            ssl.sslParameters = params
            ssl.startHandshake()
            ssl
        } else raw
        val path = buildString {
            append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            if (uri.rawQuery != null) append('?').append(uri.rawQuery)
        }
        val hostHeader = if ((https && port == 443) || (!https && port == 80)) authorityHost else "$authorityHost:$port"
        val accept = extraHeaders.entries.firstOrNull { it.key.equals("Accept", true) }?.value ?: "*/*"
        val request = buildString {
            append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("User-Agent: Wisp/${com.wisp.app.BuildConfig.VERSION_NAME}\r\n")
            append("Accept: ").append(accept.replace(Regex("[\\r\\n]"), " ")).append("\r\n")
            append("Accept-Encoding: identity\r\n")
            append("Connection: close\r\n")
            for ((k, v) in extraHeaders) {
                if (k.equals("Accept", true) || k.equals("User-Agent", true) || k.equals("Host", true) ||
                    k.equals("Connection", true) || k.equals("Accept-Encoding", true)) continue
                if (k.isBlank() || k.any { it == '\r' || it == '\n' || it == ':' } || v.any { it == '\r' || it == '\n' }) continue
                append(k).append(": ").append(v).append("\r\n")
            }
            append("\r\n")
        }
        connection.getOutputStream().let {
            it.write(request.toByteArray(Charsets.UTF_8))
            it.flush()
        }
        val input = BufferedInputStream(connection.getInputStream())
        val statusLine = readLine(input) ?: throw IllegalStateException("服务器未返回响应")
        val parts = statusLine.split(' ', limit = 3)
        if (parts.size < 2 || !parts[0].startsWith("HTTP/")) throw IllegalStateException("服务器响应无效")
        val status = parts[1].toIntOrNull() ?: throw IllegalStateException("状态码无效")
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: error("响应头不完整")
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val noBody = method.equals("HEAD", true) || status == 204 || status == 304 ||
            (status in 100..199)
        val length = headers["content-length"]?.let { it.toLongOrNull() ?: error("响应长度无效") }
        if (status == 204 && (headers.containsKey("transfer-encoding") || (length ?: 0L) != 0L)) {
            error("204 响应包含异常正文")
        }
        val body = when {
            noBody -> ""
            headers["transfer-encoding"]?.equals("chunked", ignoreCase = true) == true -> readChunks(input, maxBodyBytes)
            else -> readBounded(input, length?.coerceAtMost(maxBodyBytes.toLong())?.toInt(), maxBodyBytes)
        }
        return ProbeHttpResponse(status, headers, body, 0)
    }

    /** Decode framing before parsing exit-IP responses, keeping the same byte cap as fixed bodies. */
    private fun readChunks(input: InputStream, limit: Int): String {
        val body = java.io.ByteArrayOutputStream()
        while (body.size() < limit) {
            val size = readLine(input)?.substringBefore(';')?.trim()?.toLongOrNull(16)
                ?.takeIf { it >= 0 } ?: error("分块响应无效")
            if (size == 0L) break
            val take = minOf(size, (limit - body.size()).toLong()).toInt()
            body.write(readExact(input, take))
            if (body.size() == limit) break
            check(readLine(input) == "") { "分块响应不完整" }
        }
        return body.toString(Charsets.UTF_8.name())
    }

    private fun readBounded(input: InputStream, contentLength: Int?, limit: Int): String {
        val buf = java.io.ByteArrayOutputStream()
        if (contentLength != null && contentLength in 0..limit) {
            val data = ByteArray(contentLength)
            var off = 0
            while (off < contentLength) {
                val n = input.read(data, off, contentLength - off)
                if (n < 0) break
                off += n
            }
            buf.write(data, 0, off)
        } else {
            val chunk = ByteArray(4096)
            while (buf.size() < limit) {
                val n = input.read(chunk, 0, minOf(chunk.size, limit - buf.size()))
                if (n < 0) break
                buf.write(chunk, 0, n)
            }
        }
        return buf.toString(Charsets.UTF_8.name())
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
            if (sb.length > 16_384) throw IllegalStateException("响应头过长")
        }
    }

    private fun readExact(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) throw IllegalStateException("响应不完整")
            off += r
        }
        return buf
    }

    private fun isIpLiteral(host: String): Boolean =
        host.contains(':') || host.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$"))

    companion object {
        /**
         * Built-in independent HTTPS targets (CONTRACT §10 A). Both answer 204 with no body;
         * captive portals, error pages and redirects fail validation instead of counting as latency.
         */
        val SPEED_TARGETS: List<TestTarget> = listOf(
            TestTarget("https://www.gstatic.com/generate_204"),
            TestTarget("https://cp.cloudflare.com/generate_204"),
        )
    }
}
