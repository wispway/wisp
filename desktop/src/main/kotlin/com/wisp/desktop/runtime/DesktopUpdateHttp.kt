package com.wisp.desktop.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Only transport operations may trigger a direct retry, never disk writes or callbacks. */
private class TransportFailure(val error: IOException) : Exception(error)

internal fun <T> readUpdateNetwork(block: () -> T): T = try {
    block()
} catch (e: IOException) {
    if (generateSequence<Throwable>(e) { it.cause }.any {
            it is SSLException || it is ProtocolException || it is java.security.cert.CertificateException
        }) throw e
    throw TransportFailure(e)
}

private fun isPreConnectFailure(e: IOException): Boolean =
    generateSequence<Throwable>(e) { it.cause }.any { it is ConnectException || it is NoRouteToHostException }

private fun isIdempotentMethod(method: String): Boolean =
    method.equals("GET", ignoreCase = true) || method.equals("HEAD", ignoreCase = true)

// OkHttp can retry a repeatable POST internally (including 503 Retry-After: 0).
private fun Request.singleAttempt(): Request {
    val original = body ?: return this
    return newBuilder().method(method, object : RequestBody() {
        override fun isOneShot() = true
        override fun contentType() = original.contentType()
        override fun contentLength() = original.contentLength()
        override fun writeTo(sink: BufferedSink) = original.writeTo(sink)
    }).build()
}

private fun InetAddress.isLocalDestination(): Boolean = isLoopbackAddress || isAnyLocalAddress ||
    isLinkLocalAddress || isSiteLocalAddress || isMulticastAddress ||
    (address.size == 16 && (address[0].toInt() and 0xfe) == 0xfc)

private fun isLocalRedirect(host: String): Boolean {
    val name = host.trimEnd('.')
    if (name == "localhost" || name.endsWith(".localhost")) return true
    if (':' !in name && !name.all { it.isDigit() || it == '.' }) return false
    return runCatching { InetAddress.getByName(name).isLocalDestination() }.getOrDefault(true)
}

private fun isLoopback(host: String): Boolean = host.trimEnd('.').equals("localhost", true) ||
    ((':' in host || host.all { it.isDigit() || it == '.' }) &&
        runCatching { InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false))

// DesktopHttp accepts HTTP only for local development servers. Check the actual
// connect addresses as well: the name may resolve differently after validation.
private val loopbackDns = object : Dns {
    override fun lookup(hostname: String): List<InetAddress> = Dns.SYSTEM.lookup(hostname)
        .filter { it.isLoopbackAddress }.ifEmpty { throw UnknownHostException("非本机更新地址") }
}

internal fun bypassWindowsProxy(url: HttpUrl, overrides: String?): Boolean {
    val host = url.host
    val authority = if (':' in host) "[$host]" else host
    return overrides.orEmpty().split(';').any { entry ->
        val rule = entry.trim().lowercase()
        if (rule == "<local>") return@any '.' !in host && ':' !in host
        if (rule.isEmpty()) return@any false
        val pattern = Regex(rule.split('*').joinToString(".*") { Regex.escape(it) })
        pattern.matches(authority) || pattern.matches("$authority:${url.port}")
    }
}

/** Blocking response consumption runs on the caller's IO dispatcher. Keep the
 * cancellation handler installed until the response (including its body) closes. */
internal class DesktopUpdateHttp(
    private val base: OkHttpClient,
    private val localMixedPort: Int?,
    private val systemProxy: () -> SystemProxySnapshot?,
) {
    private val system by lazy(systemProxy)

    internal fun proxyFor(url: HttpUrl): Proxy? {
        if (!url.isHttps || isLoopback(url.host)) return Proxy.NO_PROXY
        if (localMixedPort != null && localMixedPort in 1..65535) {
            return DesktopUpdateChecker.resolveEffectiveProxy(localMixedPort)
        }
        val settings = system ?: return null // preserve the caller's ProxySelector / explicit proxy
        if (bypassWindowsProxy(url, settings.proxyOverride)) return Proxy.NO_PROXY
        return DesktopUpdateChecker.parseWindowsProxyServer(settings.proxyServer) ?: Proxy.NO_PROXY
    }

    suspend fun <T : Any> get(request: Request, consume: (Response) -> T): T =
        execute(
            request = request,
            allowRedirects = true,
            redirectValidator = { DesktopUpdateChecker.isSafeHttpsUrl(it.toString()) },
            consume = consume,
        )

    suspend fun <T : Any> execute(
        request: Request,
        allowRedirects: Boolean = false,
        redirectValidator: (HttpUrl) -> Boolean = { DesktopUpdateChecker.isSafeHttpsUrl(it.toString()) },
        consume: (Response) -> T,
    ): T {
        val context = currentCoroutineContext()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(base.callTimeoutMillis.toLong())
        val readOnly = isIdempotentMethod(request.method)
        var next = if (readOnly) request else request.singleAttempt()
        var redirects = 0
        var directRetry = false
        while (true) {
            context.ensureActive()
            val proxy = if (directRetry) Proxy.NO_PROXY else proxyFor(next.url)
            val builder = base.newBuilder().followRedirects(false).followSslRedirects(false)
            var started = false
            if (!readOnly) {
                builder.retryOnConnectionFailure(false)
                builder.addNetworkInterceptor { chain ->
                    started = true
                    chain.proceed(chain.request())
                }
            }
            if (!next.url.isHttps) builder.dns(loopbackDns)
            if (next.url.host != request.url.host) {
                // Filter the actual direct dial, not a preliminary DNS lookup. Proxy
                // endpoints themselves may legitimately be local.
                val target = next.url.host
                builder.dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        val addresses = base.dns.lookup(hostname)
                        if (hostname != target) return addresses
                        return addresses.filterNot { it.isLocalDestination() }
                            .ifEmpty { throw UnknownHostException("无效的重定向地址") }
                    }
                })
            }
            if (proxy != null) builder.proxy(proxy)
            val call = builder.build().newCall(next)
            if (base.callTimeoutMillis > 0) call.timeout().deadlineNanoTime(deadline)
            var redirect: Request? = null
            try {
                val result = suspendCancellableCoroutine<T?> { continuation ->
                    continuation.invokeOnCancellation { call.cancel() }
                    continuation.resumeWith(runCatching {
                        context.ensureActive()
                        readUpdateNetwork { call.execute() }.use { response ->
                            context.ensureActive()
                            started = true
                            if (!readOnly || !allowRedirects || !response.isRedirect) return@use consume(response)
                            // Never carry the loopback HTTP exception to a redirect.
                            val location = response.header("Location")?.let { next.url.resolve(it) }
                            require(next.url.isHttps && location != null && ++redirects <= 10 &&
                                location.isHttps && redirectValidator(location) &&
                                (location.host == next.url.host || !isLocalRedirect(location.host))
                            ) { "无效的更新重定向" }
                            redirect = next.newBuilder().url(location).apply {
                                if (location.host != next.url.host || location.port != next.url.port) {
                                    removeHeader("Authorization")
                                    removeHeader("Cookie")
                                }
                            }.build()
                            null
                        }
                    })
                }
                context.ensureActive()
                if (result != null) return result
                next = checkNotNull(redirect)
                directRetry = false
            } catch (failure: TransportFailure) {
                context.ensureActive()
                val canRetryDirect = !call.isCanceled() &&
                    proxy != null &&
                    proxy != Proxy.NO_PROXY &&
                    (readOnly || (!started && isPreConnectFailure(failure.error)))
                if (!canRetryDirect) throw failure.error
                directRetry = true
            }
        }
    }
}
