package com.wisp.app.data

import com.wisp.core.model.Codes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.util.concurrent.TimeUnit

class SubFetchException(val code: String, message: String) : Exception(message)

class WispHttp {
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
        const val MAX_SUBSCRIPTION_BYTES = 10 * 1024 * 1024
        const val MAX_RESOURCE_BYTES = 5 * 1024 * 1024
    }

    /** Subscription download result: body text plus the raw `Subscription-Userinfo` header, if any. */
    data class SubscriptionResponse(val text: String, val userinfoHeader: String?)

    suspend fun fetchSubscription(url: String): String = fetchSubscriptionWithHeader(url).text

    suspend fun fetchSubscriptionWithHeader(url: String): SubscriptionResponse = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw SubFetchException(Codes.E_SUB_005, "订阅地址必须以 http:// 或 https:// 开头")
        }
        try {
            val request = Request.Builder().url(url).header("User-Agent", "Wisp/${com.wisp.app.BuildConfig.VERSION_NAME}").build()
            subscriptionClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw SubFetchException(Codes.E_SUB_002, "订阅服务器返回 HTTP ${response.code}")
                }
                val header = response.header("Subscription-Userinfo")
                val body = response.body ?: throw SubFetchException(Codes.E_SUB_004, "订阅响应为空")
                val bytes = readLimited(body.byteStream(), MAX_SUBSCRIPTION_BYTES)
                    ?: throw SubFetchException(Codes.E_SUB_003, "订阅内容超过 10 MB 上限")
                if (bytes.isEmpty()) throw SubFetchException(Codes.E_SUB_004, "订阅响应为空")
                val text = bytes.toString(Charsets.UTF_8)
                if (text.isBlank()) throw SubFetchException(Codes.E_SUB_004, "订阅响应为空")
                SubscriptionResponse(text, header)
            }
        } catch (e: SubFetchException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw SubFetchException(Codes.E_SUB_001, "订阅请求超时")
        } catch (e: InterruptedIOException) {
            throw SubFetchException(Codes.E_SUB_001, "订阅请求超时")
        } catch (e: IOException) {
            throw SubFetchException(Codes.E_SUB_005, subscriptionFailure(e))
        } catch (e: IllegalArgumentException) {
            throw SubFetchException(Codes.E_SUB_005, "订阅地址无效")
        }
    }

    /**
     * Bounded, read-only subscription URL reachability check (CONTRACT §12.3).
     * Uses the same UA, redirect policy and TLS constraints as subscription downloads, but never
     * imports content, writes files or touches lastSuccessAt. Returns null on HTTP 2xx headers or a
     * short sanitized reason that never contains the URL, path, query or credentials.
     */
    suspend fun checkSubscriptionAddress(url: String): String? {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return "订阅地址无效"
        val request = try {
            Request.Builder().url(url).header("User-Agent", "Wisp/${com.wisp.app.BuildConfig.VERSION_NAME}").build()
        } catch (_: Throwable) {
            return "订阅地址无效"
        }
        return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            val call = addressCheckClient.newCall(request)
            continuation.invokeOnCancellation { runCatching { call.cancel() } }
            val outcome: String? = try {
                call.execute().use { response ->
                    if (response.isSuccessful) null else "订阅服务器返回 HTTP ${response.code}"
                }
            } catch (e: SocketTimeoutException) {
                "地址连接超时"
            } catch (e: InterruptedIOException) {
                "地址连接超时"
            } catch (e: IllegalArgumentException) {
                "订阅地址无效"
            } catch (e: IOException) {
                subscriptionFailure(e)
            }
            if (continuation.isActive) {
                continuation.resumeWith(Result.success(outcome))
            }
        }
    }

    private fun subscriptionFailure(e: IOException) = when (e) {
        is UnknownHostException -> "域名解析失败"
        is SSLException -> "安全连接失败"
        else -> "无法连接订阅服务器"
    }

    /** Downloads a resource with the 8 s single-request timeout. Never throws; returns null on any failure. */
    suspend fun fetchResource(url: String): ByteArray? = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@withContext null
        try {
            val request = Request.Builder().url(url).header("User-Agent", "Wisp/${com.wisp.app.BuildConfig.VERSION_NAME}").build()
            resourceClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body ?: return@withContext null
                val bytes = readLimited(body.byteStream(), MAX_RESOURCE_BYTES) ?: return@withContext null
                if (bytes.isEmpty()) null else bytes
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun readLimited(input: java.io.InputStream, limit: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        input.use { stream ->
            while (true) {
                val read = stream.read(buf)
                if (read < 0) break
                total += read
                if (total > limit) return null
                out.write(buf, 0, read)
            }
        }
        return out.toByteArray()
    }
}
