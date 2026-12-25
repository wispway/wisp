package com.wisp.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

data class EgressInfo(
    val ip: String,
    val country: String,
    val regionOrCity: String,
    val isp: String,
    val latencyMs: Int,
) {
    val locationLabel: String
        get() = listOf(country, regionOrCity)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" · ")
            .ifBlank { "未知地区" }
}

sealed interface EgressLookupResult {
    data class Ok(val info: EgressInfo) : EgressLookupResult
    data class Error(val message: String) : EgressLookupResult
}

/**
 * Pure on-demand egress IP & geo lookup (v1.4.0):
 * Runs ONLY when explicitly tapped by the user; zero background traffic.
 */
object EgressChecker {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    suspend fun lookup(): EgressLookupResult = withContext(Dispatchers.IO) {
        val endpoints = listOf(
            "https://api.ip.sb/geoip" to ::parseIpSb,
            "https://ipinfo.io/json" to ::parseIpInfo,
        )
        var lastError = "查询超时，请确认网络或代理可用"
        for ((url, parser) in endpoints) {
            val start = System.currentTimeMillis()
            val parsed = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Wisp")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        lastError = "出口查询服务返回异常（${resp.code}）"
                        return@use null
                    }
                    val body = resp.body?.string().orEmpty()
                    val latency = (System.currentTimeMillis() - start).toInt().coerceAtLeast(1)
                    parser(body, latency)
                }
            }.getOrNull()
            if (parsed != null) return@withContext EgressLookupResult.Ok(parsed)
        }
        EgressLookupResult.Error(lastError)
    }

    internal fun parseIpSb(raw: String, latencyMs: Int): EgressInfo? {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val ip = obj["ip"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val country = obj["country"]?.jsonPrimitive?.content?.trim().orEmpty()
        val city = obj["city"]?.jsonPrimitive?.content?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: obj["region"]?.jsonPrimitive?.content?.trim().orEmpty()
        val isp = obj["isp"]?.jsonPrimitive?.content?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: obj["organization"]?.jsonPrimitive?.content?.trim().orEmpty()
        return EgressInfo(ip = ip, country = country, regionOrCity = city, isp = isp, latencyMs = latencyMs)
    }

    internal fun parseIpInfo(raw: String, latencyMs: Int): EgressInfo? {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val ip = obj["ip"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val country = obj["country"]?.jsonPrimitive?.content?.trim().orEmpty()
        val city = obj["city"]?.jsonPrimitive?.content?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: obj["region"]?.jsonPrimitive?.content?.trim().orEmpty()
        val org = obj["org"]?.jsonPrimitive?.content?.trim().orEmpty()
        return EgressInfo(ip = ip, country = country, regionOrCity = city, isp = org, latencyMs = latencyMs)
    }
}

/** Resolves device LAN IPv4 addresses for LAN proxy sharing display (excludes loopback & TUN interfaces). */
object LanAddressResolver {
    fun localIpv4Addresses(): List<String> = runCatching {
        val out = LinkedHashSet<String>()
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
        while (ifaces.hasMoreElements()) {
            val iface = ifaces.nextElement() ?: continue
            val name = iface.name.orEmpty().lowercase()
            if (!iface.isUp || iface.isLoopback) continue
            if (name.startsWith("tun") || name.startsWith("dummy") || name.startsWith("lo")) continue
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    addr.hostAddress?.takeIf { it.isNotBlank() }?.let(out::add)
                }
            }
        }
        // Prefer standard Wi-Fi/hotspot 192.168.x.x first, then 10.x / 172.x
        out.sortedWith(compareByDescending<String> { it.startsWith("192.168.") }.thenBy { it })
    }.getOrDefault(emptyList())
}
