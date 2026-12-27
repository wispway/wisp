package com.wisp.app.data

import com.wisp.core.model.Codes
import com.wisp.core.parse.SubscriptionIntelligence
import com.wisp.core.parse.SubscriptionNotice
import com.wisp.core.policy.parseIpAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

class SubFetchException(
    val code: String,
    message: String,
    val httpCode: Int? = null,
    val userinfoHeader: String? = null,
    val contentType: String? = null,
    val bodySample: String? = null,
    val announce: String? = null,
    val webPageUrl: String? = null,
) : Exception(message)

private fun SubFetchException.hasProviderMessage(): Boolean {
    val body = bodySample?.trimStart()?.removePrefix("\uFEFF")?.trimStart() ?: return false
    // A plain gateway 5xx is transient, whereas a structured API response is authoritative.
    if (httpCode != 403 && !body.startsWith('{')) return false
    val message = SubscriptionIntelligence.extractServerMessage(body, contentType) ?: return false
    return !message.equals("Forbidden", true) && !message.equals("403 Forbidden", true)
}

/** Only transport failures and potentially route-dependent status codes justify a second path. */
internal suspend fun <T> withDirectFallback(useProxy: Boolean, attempt: suspend (Boolean) -> T): T {
    if (!useProxy) return attempt(false)
    val first = try {
        return attempt(true)
    } catch (e: SubFetchException) {
        if (e.httpCode != 403 && e.httpCode !in 500..599) throw e
        if (e.code == Codes.E_SUB_EXPIRED || e.code == Codes.E_SUB_EXHAUSTED ||
            !e.announce.isNullOrBlank() || SubscriptionUserinfo.parse(e.userinfoHeader) != null ||
            e.hasProviderMessage()
        ) throw e
        e
    } catch (e: IOException) {
        if (e is SSLException || e is ProtocolException) throw e
        e
    }
    currentCoroutineContext().ensureActive()
    return try {
        attempt(false)
    } catch (e: IOException) {
        // A real server reply carries more information than an unreachable fallback.
        throw if (first is SubFetchException) first else e
    }
}

class WispHttp(
    @Volatile private var probeTransport: ProbeTransport? = null,
    @Volatile private var activeProxyNodeId: () -> String? = { null },
) {
    fun attachProxyTransport(transport: ProbeTransport, activeNodeId: () -> String?) {
        probeTransport = transport
        activeProxyNodeId = activeNodeId
    }

    private val subscriptionClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .build()

    private val addressCheckClient = subscriptionClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private val resourceClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .build()

    companion object {
        const val MAX_SUBSCRIPTION_BYTES = com.wisp.core.parse.ProfileParser.MAX_INPUT_BYTES
        const val MAX_RESOURCE_BYTES = 5 * 1024 * 1024
        const val MAX_ERROR_SAMPLE_BYTES = 8 * 1024

        /** Full subscription mode (default): requests Clash/Mihomo format & full metadata headers. */
        const val UA_MODE_FULL = "clash"
        /** Raw node-link mode: requests minimal/Base64 subscription format. */
        const val UA_MODE_RAW = "base64"
        /** Subscription fetch routing modes (v2.2.0). */
        const val FETCH_PROXY_AUTO = "auto"
        const val FETCH_PROXY_ONLY = "proxy"
        const val FETCH_PROXY_DIRECT = "direct"

        fun subscriptionUserAgent(uaMode: String? = null, customUa: String? = null): String {
            val cleaned = customUa?.replace(Regex("[\\r\\n]"), " ")?.trim()?.take(180)
            if (!cleaned.isNullOrEmpty()) return cleaned
            return when (uaMode) {
                UA_MODE_RAW -> "Wisp/${com.wisp.app.BuildConfig.VERSION_NAME}"
                else -> "clash-verge/v2.2.3 (Wisp/${com.wisp.app.BuildConfig.VERSION_NAME}; mihomo)"
            }
        }

        internal fun isLoopbackUrl(url: String): Boolean {
            val host = runCatching { URI(url).host?.lowercase()?.removeSurrounding("[", "]") }.getOrNull() ?: return false
            if (host == "localhost") return true
            val address = parseIpAddress(host) ?: return false
            return java.net.InetAddress.getByAddress(address).isLoopbackAddress
        }
    }

    /** Full subscription download result including standard response metadata headers. */
    data class SubscriptionResponse(
        val text: String,
        val userinfoHeader: String?,
        val suggestedName: String? = null,
        val updateIntervalHours: Int? = null,
        val webPageUrl: String? = null,
        val announce: String? = null,
        val contentType: String? = null,
    )

    suspend fun fetchSubscription(
        url: String,
        uaMode: String? = null,
        customUa: String? = null,
        fetchProxyMode: String? = null,
    ): String = fetchSubscriptionWithHeader(url, uaMode, customUa, fetchProxyMode).text

    suspend fun fetchSubscriptionWithHeader(
        url: String,
        uaMode: String? = null,
        customUa: String? = null,
        fetchProxyMode: String? = null,
    ): SubscriptionResponse = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw SubFetchException(Codes.E_SUB_005, "订阅地址必须以 http:// 或 https:// 开头")
        }
        val request = try {
            Request.Builder()
                .url(url)
                .header("User-Agent", subscriptionUserAgent(uaMode, customUa))
                .build()
        } catch (_: IllegalArgumentException) {
            throw SubFetchException(Codes.E_SUB_005, "订阅地址无效")
        }
        try {
            when (fetchProxyMode) {
                FETCH_PROXY_ONLY -> {
                    if (!shouldUseProxy(url)) {
                        throw SubFetchException(Codes.E_SUB_005, "请先启动代理连接后再经由代理更新")
                    }
                    withClient(subscriptionClient, viaProxy = true) { client ->
                        execute(client, request, ::parseSubscriptionResponse)
                    }
                }
                FETCH_PROXY_DIRECT -> {
                    withClient(subscriptionClient, viaProxy = false) { client ->
                        execute(client, request, ::parseSubscriptionResponse)
                    }
                }
                else -> {
                    withDirectFallback(shouldUseProxy(url)) { viaProxy ->
                        withClient(subscriptionClient, viaProxy) { client ->
                            execute(client, request, ::parseSubscriptionResponse)
                        }
                    }
                }
            }
        } catch (e: SubFetchException) {
            throw e
        } catch (e: InterruptedIOException) {
            throw SubFetchException(Codes.E_SUB_001, "订阅请求超时")
        } catch (e: IOException) {
            throw SubFetchException(Codes.E_SUB_005, subscriptionFailure(e))
        }
    }

    private suspend fun <T> execute(client: OkHttpClient, request: Request, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            val result = runCatching { call.execute().use(read) }
            if (continuation.isActive) continuation.resumeWith(result)
        }

    private fun errorSample(response: Response): String? = try {
        response.body?.let { readTruncated(it.byteStream(), MAX_ERROR_SAMPLE_BYTES) }
            ?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
    } catch (_: IOException) {
        null // Status and headers remain authoritative even if the error body is incomplete.
    }

    private fun statusFailure(response: Response, message: String) = SubFetchException(
        Codes.E_SUB_002, message, response.code,
        userinfoHeader = response.header("Subscription-Userinfo"),
        contentType = response.header("Content-Type"),
        bodySample = if (response.code == 403 || response.code in 500..599) errorSample(response) else null,
        announce = response.header("Announce"),
    )

    private fun parseSubscriptionResponse(response: Response): SubscriptionResponse {
        val userinfoHeader = response.header("Subscription-Userinfo")
        val contentType = response.header("Content-Type")
        val announce = SubscriptionIntelligence.decodeMaybeBase64Header(response.header("Announce"))
        val webPageUrl = (response.header("Profile-Web-Page-Url") ?: response.header("Support-Url"))
            ?.trim()
            ?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        val suggestedName = SubscriptionIntelligence.decodeMaybeBase64Header(response.header("Profile-Title"))
            ?: SubscriptionIntelligence.parseContentDispositionName(response.header("Content-Disposition"))
        val updateIntervalHours = response.header("Profile-Update-Interval")
            ?.trim()
            ?.toIntOrNull()
            ?.takeIf { it in 1..720 }

        val parsedInfo = SubscriptionUserinfo.parse(userinfoHeader)
        val freshExpired = parsedInfo?.isExpired() == true
        val freshExhausted = parsedInfo?.exhausted == true
        val headerNotices = announce?.let { listOf(SubscriptionNotice(it, SubscriptionNotice.SOURCE_HEADER)) }.orEmpty()

        if (!response.isSuccessful) {
            val sampleText = errorSample(response)
            val classified = SubscriptionIntelligence.classifyFailure(
                rawBody = sampleText,
                notices = headerNotices,
                userinfoExpired = freshExpired,
                userinfoExhausted = freshExhausted,
                httpCode = response.code,
                contentType = contentType,
            )
            throw SubFetchException(
                code = classified?.code ?: Codes.E_SUB_002,
                message = classified?.message ?: "订阅服务器返回 HTTP ${response.code}",
                httpCode = response.code,
                userinfoHeader = userinfoHeader,
                contentType = contentType,
                bodySample = sampleText,
                announce = announce,
                webPageUrl = webPageUrl,
            )
        }

        val body = response.body
        val bytes = body?.takeIf { it.contentLength() <= MAX_SUBSCRIPTION_BYTES }?.let { readLimited(it.byteStream(), MAX_SUBSCRIPTION_BYTES) }
        if (body != null && bytes == null) {
            throw SubFetchException(
                Codes.E_SUB_003,
                "订阅内容超过 10 MB 上限",
                httpCode = response.code,
                userinfoHeader = userinfoHeader,
                contentType = contentType,
                announce = announce,
                webPageUrl = webPageUrl,
            )
        }
        val text = bytes?.toString(Charsets.UTF_8).orEmpty()
        if (text.isBlank()) {
            val classified = SubscriptionIntelligence.classifyFailure(
                rawBody = null,
                notices = headerNotices,
                userinfoExpired = freshExpired,
                userinfoExhausted = freshExhausted,
                httpCode = response.code,
                contentType = contentType,
            )
            throw SubFetchException(
                code = classified?.code ?: Codes.E_SUB_004,
                message = classified?.message ?: "订阅响应为空",
                httpCode = response.code,
                userinfoHeader = userinfoHeader,
                contentType = contentType,
                announce = announce,
                webPageUrl = webPageUrl,
            )
        }
        return SubscriptionResponse(
            text = text,
            userinfoHeader = userinfoHeader,
            suggestedName = suggestedName,
            updateIntervalHours = updateIntervalHours,
            webPageUrl = webPageUrl,
            announce = announce,
            contentType = contentType,
        )
    }

    /**
     * Bounded, read-only subscription URL reachability check (CONTRACT §12.3).
     * Routes through the active proxy node when connected (with automatic direct fallback),
     * never imports content or leaks the URL/query, and reports structured `Subscription-Userinfo`
     * expiry/exhaustion even on HTTP 2xx.
     */
    suspend fun checkSubscriptionAddress(url: String): String? = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@withContext "订阅地址无效"
        try {
            val request = Request.Builder().url(url).header("User-Agent", subscriptionUserAgent(UA_MODE_RAW)).build()
            withDirectFallback(shouldUseProxy(url)) { viaProxy ->
                withClient(addressCheckClient, viaProxy) { client ->
                    execute(client, request) { response ->
                        val header = response.header("Subscription-Userinfo")
                        val info = SubscriptionUserinfo.parse(header)
                        when {
                            info?.isExpired() == true -> "订阅已到期"
                            info?.exhausted == true -> "订阅流量已用尽"
                            response.isSuccessful -> null
                            else -> throw statusFailure(response, "订阅服务器返回 HTTP ${response.code}")
                        }
                    }
                }
            }
        } catch (e: SubFetchException) {
            e.message
        } catch (_: InterruptedIOException) {
            "地址连接超时"
        } catch (_: IllegalArgumentException) {
            "订阅地址无效"
        } catch (e: IOException) {
            subscriptionFailure(e)
        }
    }

    private fun subscriptionFailure(e: IOException) = when (e) {
        is UnknownHostException -> "域名解析失败"
        is SSLException -> "安全连接失败"
        else -> "无法连接订阅服务器"
    }

    /** Downloads a resource with the 8 s single-request timeout, proxy-accelerated when VPN is connected. */
    suspend fun fetchResource(url: String): ByteArray? =
        fetchBounded(url, resourceClient, MAX_RESOURCE_BYTES, subscriptionUserAgent(UA_MODE_RAW))

    internal suspend fun fetchBounded(
        url: String,
        base: OkHttpClient,
        maxBytes: Int,
        userAgent: String,
        allowed: () -> Boolean = { true },
    ): ByteArray? = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@withContext null
        try {
            val request = Request.Builder().url(url).header("User-Agent", userAgent).build()
            withDirectFallback(shouldUseProxy(url)) { viaProxy ->
                if (!allowed()) return@withDirectFallback null
                withClient(base, viaProxy) { client ->
                    if (!allowed()) return@withClient null
                    execute(client, request) { response ->
                        if (!response.isSuccessful) throw statusFailure(response, "HTTP ${response.code}")
                        val body = response.body ?: return@execute null
                        if (body.contentLength() > maxBytes) return@execute null
                        readLimited(body.byteStream(), maxBytes, allowed)?.takeIf { it.isNotEmpty() }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun shouldUseProxy(url: String): Boolean =
        !isLoopbackUrl(url) && probeTransport != null && !activeProxyNodeId().isNullOrBlank()

    private suspend fun <T> withClient(
        base: OkHttpClient,
        viaProxy: Boolean,
        block: suspend (OkHttpClient) -> T,
    ): T {
        val nodeId = if (viaProxy) activeProxyNodeId()?.takeIf { it.isNotBlank() } else null
        val transport = if (viaProxy) probeTransport else null
        if (!viaProxy) return block(base)
        if (transport == null || nodeId == null) throw IOException("代理连接已结束")
        var selected = false
        return try {
            transport.withNode(nodeId) { endpoint ->
                selected = true
                val pool = ConnectionPool(2, 10, TimeUnit.SECONDS)
                val proxied = base.newBuilder()
                    .connectionPool(pool)
                    .socketFactory(Socks5TunnelSocketFactory(endpoint))
                    .dns(ProxyRemoteDns)
                    .build()
                try {
                    block(proxied)
                } finally {
                    pool.evictAll()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (selected) throw e
            throw IOException("代理节点不可用", e)
        }
    }

    private fun readTruncated(input: java.io.InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4 * 1024)
        var total = 0
        input.use { stream ->
            while (total < limit) {
                val toRead = minOf(buf.size, limit - total)
                val read = stream.read(buf, 0, toRead)
                if (read < 0) break
                total += read
                out.write(buf, 0, read)
            }
        }
        return out.toByteArray()
    }
}

internal fun readLimited(input: java.io.InputStream, limit: Int, allowed: () -> Boolean = { true }): ByteArray? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0
    input.use { stream ->
        while (true) {
            val read = stream.read(buf)
            if (read < 0) break
            // Recheck on the first block and each 256 KiB, not one binder call per packet.
            if (total == 0 || (total shr 18) != ((total + read) shr 18)) {
                if (!allowed()) return null
            }
            total += read
            if (total > limit) return null
            out.write(buf, 0, read)
        }
    }
    return out.toByteArray()
}

internal fun ResponseBody.readLimitedText(limit: Int): String? {
    if (contentLength() > limit) return null
    return readLimited(byteStream(), limit)?.toString(Charsets.UTF_8)?.removePrefix("\uFEFF")
}
