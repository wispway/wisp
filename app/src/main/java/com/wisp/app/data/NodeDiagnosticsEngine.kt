package com.wisp.app.data

import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.policy.NodePerformanceSnapshot
import com.wisp.core.policy.ServiceDefinition
import com.wisp.core.policy.ServiceProbeStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

data class BurstLatencyResult(
    val avgMs: Int?,
    val minMs: Int?,
    val maxMs: Int?,
    val jitterMs: Int?,
    val lossPercent: Int,
)

data class ExitNetworkDetails(
    val ip: String,
    val countryCode: String? = null,
    val region: String? = null,
    val isp: String? = null,
    val asn: String? = null,
)

/**
 * Two-tier honest node testing engine (v1.10.0):
 * - Tier 1 (Lightweight — negligible data, safe for batch & strategy groups):
 *   consecutive HTTP latency burst + jitter/loss, exit IP/country/ISP/ASN, IPv4/IPv6 dual-stack,
 *   and honest service reachability (REACHABLE / RESTRICTED / UNREACHABLE).
 * - Tier 2 (Deep — explicit user-triggered single-node action):
 *   bounded real download throughput test (capped at 5 MB / 6 s) and real RFC 1928 SOCKS5 UDP ASSOCIATE check.
 */
class NodeDiagnosticsEngine(
    private val probe: NodeProbe,
    private val transport: ProbeTransport,
    private val testStore: NodeTestStore,
    private val qualityStore: NodeQualityStore? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val baseDownloadClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /**
     * Tier 1: Lightweight comprehensive check for one node (latency burst + jitter, exit IP/ASN,
     * IPv4/IPv6, and optional service reachability checks).
     */
    suspend fun runLightweightProbe(
        profileId: String,
        nodeId: String,
        outboundTag: String,
        serviceIds: List<String> = emptyList(),
        checkExitAndStack: Boolean = true,
        stillCurrent: () -> Boolean = { true },
        onStep: (String) -> Unit = {},
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): NodePerformanceSnapshot = withContext(Dispatchers.IO) {
        val catalog = BundledServiceCatalog.data
        val validServices = serviceIds.distinct().mapNotNull { id ->
            catalog.byId(id)?.takeIf { it.probeUrl.isNotBlank() }
        }
        val totalSteps = (if (checkExitAndStack) 2 else 1) + validServices.size
        fun report(stepFraction: Float, label: String) {
            onStep(label)
            onProgress(stepFraction.coerceIn(0.05f, 1f), label)
        }

        report(0.18f / totalSteps, "测量延迟与抖动")
        val burst = measureLatencyBurst(outboundTag, samples = 3)
        if (!stillCurrent()) return@withContext NodePerformanceSnapshot(profileId, nodeId)
        if (burst.avgMs != null) {
            qualityStore?.record(profileId, nodeId, ok = true, latencyMs = burst.avgMs)
        } else {
            qualityStore?.record(profileId, nodeId, ok = false, latencyMs = null)
        }
        var completedSteps = 1

        var exit: ExitNetworkDetails? = null
        var v4: Boolean? = null
        var v6: Boolean? = null
        val svcMap = LinkedHashMap<String, ServiceProbeStatus>()

        if (burst.avgMs != null) {
            if (checkExitAndStack) {
                report((completedSteps + 0.25f) / totalSteps, "检测出口与双栈")
                coroutineScope {
                    val exitDeferred = async { fetchExitDetails(outboundTag) }
                    val v4Deferred = async { checkIpStack(outboundTag, IPV4_CHECK_URL) }
                    val v6Deferred = async { checkIpStack(outboundTag, IPV6_CHECK_URL) }
                    exit = exitDeferred.await()
                    v4 = v4Deferred.await()
                    v6 = v6Deferred.await()
                }
                completedSteps += 1
            }
            for (def in validServices) {
                report((completedSteps + 0.25f) / totalSteps, "检测 ${def.name}")
                svcMap[def.id] = probeServiceUrl(outboundTag, def.probeUrl)
                completedSteps += 1
                report(completedSteps.toFloat() / totalSteps, "检测 ${def.name}")
            }
        } else {
            for (svcId in serviceIds.distinct()) {
                svcMap[svcId] = ServiceProbeStatus.UNREACHABLE
            }
        }
        report(1f, "整理检测结果")

        if (!stillCurrent()) return@withContext NodePerformanceSnapshot(profileId, nodeId)
        val sampledAt = clock()
        testStore.mergeUpdate(profileId, nodeId, svcMap.keys) { prev ->
            prev.copy(
                latencyAt = sampledAt,
                exitAt = if (exit != null) sampledAt else prev.exitAt,
                stackAt = if (v4 != null || v6 != null) sampledAt else prev.stackAt,
                avgLatencyMs = burst.avgMs,
                minLatencyMs = burst.minMs,
                maxLatencyMs = burst.maxMs,
                jitterMs = burst.jitterMs,
                lossPercent = burst.lossPercent,
                exitIp = if (exit == null) prev.exitIp else exit?.ip,
                exitCountryCode = if (exit == null) prev.exitCountryCode else exit?.countryCode,
                exitRegion = if (exit == null) prev.exitRegion else exit?.region,
                exitIsp = if (exit == null) prev.exitIsp else exit?.isp,
                exitAsn = if (exit == null) prev.exitAsn else exit?.asn,
                ipv4Supported = v4 ?: prev.ipv4Supported,
                ipv6Supported = v6 ?: prev.ipv6Supported,
                serviceResults = prev.serviceResults + svcMap,
            )
        }
        testStore.snapshot(profileId, nodeId) ?: NodePerformanceSnapshot(profileId, nodeId, clock())
    }

    /** Probes one specific service or custom HTTPS URL through [outboundTag] and saves the result. */
    suspend fun probeServiceForNode(
        profileId: String,
        nodeId: String,
        outboundTag: String,
        serviceKey: String,
        url: String,
        stillCurrent: () -> Boolean = { true },
    ): ServiceProbeStatus = withContext(Dispatchers.IO) {
        val status = probeServiceUrl(outboundTag, url)
        if (!stillCurrent()) return@withContext status
        testStore.mergeUpdate(profileId, nodeId, setOf(serviceKey)) { prev ->
            prev.copy(serviceResults = prev.serviceResults + (serviceKey to status))
        }
        status
    }

    /**
     * Tier 2A: Bounded on-demand real download throughput test (explicit user click only;
     * hard-capped at [maxBytes] and [maxDurationMs] to protect user quota).
     */
    suspend fun runDownloadSpeedTest(
        profileId: String,
        nodeId: String,
        outboundTag: String,
        maxBytes: Long = DEFAULT_DOWNLOAD_CAP_BYTES,
        maxDurationMs: Long = DEFAULT_DOWNLOAD_MAX_MS,
        urls: List<String> = DOWNLOAD_TEST_URLS,
        onProgressMbps: (Double) -> Unit = {},
        onProgressFraction: (Float) -> Unit = {},
    ): Double? = withContext(Dispatchers.IO) {
        val duration = maxDurationMs.coerceAtMost(DEFAULT_DOWNLOAD_MAX_MS)
        val totalCap = maxBytes.coerceAtMost(DEFAULT_DOWNLOAD_CAP_BYTES)
        var remaining = totalCap
        if (remaining <= 0 || duration <= 0) return@withContext null
        val startWall = System.nanoTime()
        val durationNanos = TimeUnit.MILLISECONDS.toNanos(duration).coerceAtLeast(1L)
        val deadline = startWall + durationNanos
        onProgressFraction(0.08f)
        // A stalled read still consumes measurement time. Never report its last burst as sustained speed.
        var partialAtDeadline: Double? = null
        val measured = withTimeoutOrNull(duration) {
            for (url in urls) {
                if (remaining <= 0 || System.nanoTime() >= deadline) break
                partialAtDeadline = null
                val result = try {
                    transport.withNode(outboundTag) { endpoint ->
                        val budget = deadline - System.nanoTime()
                        if (budget < 1_000_000L) return@withNode null
                        val pool = ConnectionPool(1, 5, TimeUnit.SECONDS)
                        val client = baseDownloadClient.newBuilder()
                            .connectionPool(pool)
                            .socketFactory(Socks5TunnelSocketFactory(endpoint))
                            .dns(ProxyRemoteDns)
                            .callTimeout(budget, TimeUnit.NANOSECONDS)
                            .build()
                        try {
                            val req = Request.Builder().url(url)
                                .header("User-Agent", "Wisp/${com.wisp.app.BuildConfig.VERSION_NAME}")
                                .header("Accept-Encoding", "identity")
                                .header("Range", "bytes=0-${remaining - 1}").build()
                            val call = client.newCall(req)
                            call.timeout().deadlineNanoTime(deadline)
                            call.execute().use { resp ->
                                if (!resp.isSuccessful) return@withNode null
                                val stream = resp.body?.byteStream() ?: return@withNode null
                                val buf = ByteArray(32 * 1024)
                                val start = System.nanoTime()
                                var bytes = 0L
                                var lastReport = start
                                fun mbps(now: Long) = bytes * 8_000.0 / (now - start).coerceAtLeast(1_000_000L)
                                while (remaining > 0 && System.nanoTime() < deadline) {
                                    val read = stream.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                                    if (read < 0) break
                                    remaining -= read
                                    bytes += read
                                    val now = System.nanoTime()
                                    if (bytes >= 32 * 1024) partialAtDeadline = mbps(deadline)
                                    if (now - lastReport >= 180_000_000L) {
                                        onProgressMbps(mbps(now))
                                        val byteFrac = (totalCap - remaining).toFloat() / totalCap.toFloat()
                                        val timeFrac = (now - startWall).toFloat() / durationNanos.toFloat()
                                        onProgressFraction(maxOf(byteFrac, timeFrac).coerceIn(0.08f, 0.96f))
                                        lastReport = now
                                    }
                                }
                                if (bytes >= 32 * 1024) mbps(System.nanoTime()) else null
                            }
                        } finally {
                            pool.evictAll()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (result != null && result > 0.0) return@withTimeoutOrNull result
            }
            null
        } ?: partialAtDeadline?.takeIf { System.nanoTime() >= deadline }
        onProgressFraction(1f)
        if (measured != null) {
            testStore.mergeUpdate(profileId, nodeId) { it.copy(downloadMbps = measured, downloadAt = clock()) }
        }
        measured
    }

    /**
     * Tier 2B: Real RFC 1928 SOCKS5 `UDP ASSOCIATE` connectivity check (sends a minimal 32-byte
     * DNS query to 1.1.1.1:53 over the node's UDP relay and verifies the matching DNS reply).
     */
    suspend fun runUdpRelayProbe(
        profileId: String,
        nodeId: String,
        outboundTag: String,
        timeoutMs: Long = 4_000L,
        dnsTargetIpv4: ByteArray = byteArrayOf(1, 1, 1, 1),
        dnsTargetPort: Int = 53,
    ): Boolean = withContext(Dispatchers.IO) {
        val supported = withTimeoutOrNull(timeoutMs) {
            runCatching {
                transport.withNode(outboundTag) { endpoint ->
                    executeSocks5UdpDnsCheck(
                        endpoint = endpoint,
                        timeoutMs = timeoutMs.toInt().coerceIn(500, 5_000),
                        dnsTargetIpv4 = dnsTargetIpv4,
                        dnsTargetPort = dnsTargetPort,
                    )
                }
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                false
            }
        } ?: false
        testStore.mergeUpdate(profileId, nodeId) { it.copy(udpSupported = supported, udpAt = clock()) }
        supported
    }

    internal suspend fun measureLatencyBurst(outboundTag: String, samples: Int = 3): BurstLatencyResult {
        val latencies = ArrayList<Int>(samples)
        for (i in 0 until samples) {
            val ms = probe.testNode(outboundTag, NodeProbe.SPEED_TARGETS, timeoutMs = 4_000L)
            if (ms != null && ms > 0) latencies += ms
        }
        return computeBurstStats(latencies, samples)
    }

    internal suspend fun probeDirectService(url: String): ServiceProbeStatus = classifyServiceOutcome(
        probe.fetchDirect(url, timeoutMs = 4_500L, maxBodyBytes = 8_192,
            headers = mapOf("Accept" to "text/html,application/json,*/*")),
    )

    internal suspend fun probeServiceUrl(outboundTag: String, url: String): ServiceProbeStatus {
        val outcome = probe.fetch(
            nodeId = outboundTag,
            url = url,
            timeoutMs = 4_500L,
            method = "GET",
            maxBodyBytes = 8_192,
            headers = mapOf("Accept" to "text/html,application/json,*/*"),
        )
        return classifyServiceOutcome(outcome)
    }

    private suspend fun checkIpStack(outboundTag: String, url: String): Boolean {
        val outcome = probe.fetch(outboundTag, url, timeoutMs = 3_000L, maxBodyBytes = 256)
        return outcome is ProbeOutcome.Ok && outcome.response.status in 200..299 && outcome.response.body.trim().isNotEmpty()
    }

    private suspend fun fetchExitDetails(outboundTag: String): ExitNetworkDetails? {
        for (url in EXIT_DETAIL_URLS) {
            val outcome = probe.fetch(outboundTag, url, timeoutMs = 4_000L, maxBodyBytes = 8_192)
            if (outcome is ProbeOutcome.Ok && outcome.response.status == 200) {
                parseExitDetailsJson(outcome.response.body)?.let { return it }
            }
        }
        return null
    }

    internal fun parseExitDetailsJson(body: String): ExitNetworkDetails? {
        val obj = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        if ((obj["success"] as? JsonPrimitive)?.booleanOrNull == false) return null
        if ((obj["error"] as? JsonPrimitive)?.booleanOrNull == true) return null
        val ip = str(obj, "ip") ?: str(obj, "query") ?: return null
        val cc = str(obj, "country_code") ?: str(obj, "countryCode")
        val country = str(obj, "country") ?: str(obj, "country_name")
        val city = str(obj, "city")
        val region = listOfNotNull(country, city?.takeIf { !it.equals(country, true) }).joinToString(" ").ifBlank { cc }
        val conn = obj["connection"] as? JsonObject
        val isp = str(conn, "isp") ?: str(conn, "org") ?: str(obj, "org") ?: str(obj, "isp")
        val asnRaw = str(conn, "asn") ?: str(obj, "asn") ?: str(obj, "as")
        val asn = asnRaw?.let { if (it.startsWith("AS", true)) it.substringBefore(' ') else "AS$it" }
        return ExitNetworkDetails(ip = ip, countryCode = cc, region = region, isp = isp, asn = asn)
    }

    private fun str(obj: JsonObject?, key: String): String? =
        (obj?.get(key) as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }

    private fun executeSocks5UdpDnsCheck(
        endpoint: ProbeEndpoint,
        timeoutMs: Int,
        dnsTargetIpv4: ByteArray = byteArrayOf(1, 1, 1, 1),
        dnsTargetPort: Int = 53,
    ): Boolean {
        Socket().use { tcp ->
            tcp.connect(InetSocketAddress("127.0.0.1", endpoint.port), timeoutMs)
            tcp.soTimeout = timeoutMs
            val out = tcp.getOutputStream()
            val input = BufferedInputStream(tcp.getInputStream())
            val user = endpoint.username.toByteArray(Charsets.UTF_8)
            val pass = endpoint.password.toByteArray(Charsets.UTF_8)

            // 1. Greeting + RFC 1929 auth
            out.write(byteArrayOf(5, 1, 2))
            out.flush()
            val g = readExact(input, 2)
            if (g[0] != 5.toByte() || g[1] != 2.toByte()) return false
            out.write(byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(pass.size.toByte()) + pass)
            out.flush()
            val a = readExact(input, 2)
            if (a[0] != 1.toByte() || a[1] != 0.toByte()) return false

            // 2. UDP ASSOCIATE (CMD = 0x03, 0.0.0.0:0)
            out.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0))
            out.flush()
            val head = readExact(input, 4)
            if (head[0] != 5.toByte() || head[1] != 0.toByte()) return false
            val atyp = head[3].toInt() and 0xFF
            val relayHost: InetAddress
            when (atyp) {
                1 -> {
                    val b = readExact(input, 4)
                    val addr = InetAddress.getByAddress(b)
                    relayHost = if (addr.isAnyLocalAddress) InetAddress.getByName("127.0.0.1") else addr
                }
                4 -> {
                    val b = readExact(input, 16)
                    val addr = InetAddress.getByAddress(b)
                    relayHost = if (addr.isAnyLocalAddress) InetAddress.getByName("127.0.0.1") else addr
                }
                3 -> {
                    val len = readExact(input, 1)[0].toInt() and 0xFF
                    val host = String(readExact(input, len), Charsets.UTF_8)
                    relayHost = InetAddress.getByName(host)
                }
                else -> return false
            }
            val portBytes = readExact(input, 2)
            val relayPort = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)
            if (relayPort <= 0) return false

            // 3. Send minimal DNS A query for cloudflare.com to 1.1.1.1:53 via SOCKS5 UDP relay
            val txId1 = 0x57.toByte()
            val txId2 = 0x50.toByte()
            val dnsQuery = buildMinimalDnsQuery(txId1, txId2)
            val dstIp = if (dnsTargetIpv4.size == 4) dnsTargetIpv4 else byteArrayOf(1, 1, 1, 1)
            val packetBytes = ByteArrayOutputStream().apply {
                // RSV(2) FRAG(1) ATYP=IPv4(1) DST.ADDR DST.PORT
                write(
                    byteArrayOf(
                        0, 0, 0, 1,
                        dstIp[0], dstIp[1], dstIp[2], dstIp[3],
                        ((dnsTargetPort ushr 8) and 0xFF).toByte(),
                        (dnsTargetPort and 0xFF).toByte(),
                    ),
                )
                write(dnsQuery)
            }.toByteArray()

            DatagramSocket().use { udp ->
                udp.soTimeout = timeoutMs
                udp.send(DatagramPacket(packetBytes, packetBytes.size, relayHost, relayPort))
                val recvBuf = ByteArray(512)
                val recv = DatagramPacket(recvBuf, recvBuf.size)
                udp.receive(recv)
                if (recv.length < 12) return false
                // Strip SOCKS5 UDP header (IPv4=10 bytes, IPv6=22 bytes, domain=7+len)
                val hdrLen = when (recvBuf[3].toInt() and 0xFF) {
                    1 -> 10
                    4 -> 22
                    3 -> 7 + (recvBuf[4].toInt() and 0xFF)
                    else -> return false
                }
                if (recv.length < hdrLen + 4) return false
                // Verify matching DNS transaction ID and response bit (QR = 1)
                return recvBuf[hdrLen] == txId1 &&
                    recvBuf[hdrLen + 1] == txId2 &&
                    ((recvBuf[hdrLen + 2].toInt() and 0x80) != 0)
            }
        }
    }

    private fun readExact(input: BufferedInputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) throw java.io.EOFException("SOCKS5 stream closed")
            off += r
        }
        return buf
    }

    companion object {
        const val DEFAULT_DOWNLOAD_CAP_BYTES = 5L * 1024 * 1024
        const val DEFAULT_DOWNLOAD_MAX_MS = 6_000L

        private const val IPV4_CHECK_URL = "https://api4.ipify.org"
        private const val IPV6_CHECK_URL = "https://api6.ipify.org"

        private val EXIT_DETAIL_URLS = listOf(
            "https://ipwho.is/",
            "https://ipapi.co/json/",
        )

        private val DOWNLOAD_TEST_URLS = listOf(
            "https://speed.cloudflare.com/__down?bytes=5000000",
            "https://cachefly.cachefly.net/5mb.test",
        )

        /** Pure helper: computes avg/min/max/jitter/loss from a burst of latency samples. */
        fun computeBurstStats(samples: List<Int>, totalAttempts: Int): BurstLatencyResult {
            val valid = samples.filter { it > 0 }
            val attempts = totalAttempts.coerceAtLeast(1)
            val loss = (((attempts - valid.size).coerceAtLeast(0) * 100.0) / attempts).roundToInt().coerceIn(0, 100)
            if (valid.isEmpty()) {
                return BurstLatencyResult(null, null, null, null, loss)
            }
            val avg = valid.average().roundToInt()
            val min = valid.min()
            val max = valid.max()
            val jitter = if (valid.size >= 2) {
                valid.map { abs(it - avg) }.average().roundToInt()
            } else 0
            return BurstLatencyResult(avg, min, max, jitter, loss)
        }

        /** Pure helper: honest classification of a service reachability HTTP probe. */
        fun classifyServiceOutcome(outcome: ProbeOutcome): ServiceProbeStatus {
            if (outcome !is ProbeOutcome.Ok) return ServiceProbeStatus.UNREACHABLE
            val resp = outcome.response
            val cfMitigated = resp.headers.entries.firstOrNull { it.key.equals("cf-mitigated", true) }?.value
            if (cfMitigated?.contains("challenge", true) == true) return ServiceProbeStatus.RESTRICTED
            return when (resp.status) {
                in 200..399 -> {
                    val lower = resp.body.take(2048).lowercase()
                    val blocked = lower.contains("not available in your country") ||
                        lower.contains("unsupported_country") ||
                        lower.contains("access denied") && lower.contains("cloudflare")
                    if (blocked) ServiceProbeStatus.RESTRICTED else ServiceProbeStatus.REACHABLE
                }
                403, 429, 451 -> ServiceProbeStatus.RESTRICTED
                else -> ServiceProbeStatus.UNREACHABLE
            }
        }

        /** Builds a standard 32-byte RFC 1035 DNS A query for `cloudflare.com`. */
        internal fun buildMinimalDnsQuery(txId1: Byte, txId2: Byte): ByteArray = byteArrayOf(
            txId1, txId2, // ID
            0x01, 0x00,   // Flags: standard query, recursion desired
            0x00, 0x01,   // QDCOUNT = 1
            0x00, 0x00,   // ANCOUNT = 0
            0x00, 0x00,   // NSCOUNT = 0
            0x00, 0x00,   // ARCOUNT = 0
            // QNAME: 10 "cloudflare" 3 "com" 0
            10, 'c'.code.toByte(), 'l'.code.toByte(), 'o'.code.toByte(), 'u'.code.toByte(),
            'd'.code.toByte(), 'f'.code.toByte(), 'l'.code.toByte(), 'a'.code.toByte(),
            'r'.code.toByte(), 'e'.code.toByte(),
            3, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0,
            0x00, 0x01,   // QTYPE = A
            0x00, 0x01,   // QCLASS = IN
        )
    }
}
