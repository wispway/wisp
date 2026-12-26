package com.wisp.app.data

import com.wisp.core.compile.LocalNetworkOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.Inet4Address
import java.net.NetworkInterface

data class EgressInfo(
    val ip: String,
    val country: String,
    val regionOrCity: String,
    val isp: String,
    val latencyMs: Int,
    val countryCode: String = "",
) {
    val locationLabel: String
        get() = listOf(country, regionOrCity)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" · ")
            .ifBlank { "未知地区" }

    val shortCode: String
        get() {
            val cc = countryCode.trim().uppercase()
            if (cc.length == 2 && cc.all { it in 'A'..'Z' }) return cc
            val c = country.trim().uppercase()
            if (c.length == 2 && c.all { it in 'A'..'Z' }) return c
            return c.take(2).ifBlank { "IP" }
        }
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
    // Wisp is excluded from its own VPN. Only the running kernel's selected-node probe
    // can report the proxy exit; neither provider may fall back to the device connection.
    internal suspend fun lookup(
        nodeId: String,
        fetch: suspend (String, String) -> ProbeOutcome,
    ): EgressLookupResult {
        val endpoints = listOf(
            "https://api.ip.sb/geoip" to ::parseIpSb,
            "https://ipinfo.io/json" to ::parseIpInfo,
        )
        for ((url, parser) in endpoints) {
            currentCoroutineContext().ensureActive()
            val response = (fetch(nodeId, url) as? ProbeOutcome.Ok)?.response ?: continue
            if (response.status !in 200..299) continue
            val info = parser(response.body, response.elapsedMs.toInt().coerceAtLeast(1)) ?: continue
            return EgressLookupResult.Ok(info)
        }
        return EgressLookupResult.Error("未能通过当前节点查询出口，请稍后重试")
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty().trim()

    private val leadingAsnPrefix = Regex("""^AS\d+\s+""", RegexOption.IGNORE_CASE)

    /**
     * Normalizes ISP / organization strings across fallback providers so `ipinfo.io` (`"AS54574 DMIT"`)
     * and `api.ip.sb` (`"DMIT"`) render consistently without raw ASN prefixes on IPv4/IPv6 switches.
     */
    internal fun normalizeIsp(raw: String): String =
        leadingAsnPrefix.replace(raw.trim(), "").trim()

    internal fun parseIpSb(raw: String, latencyMs: Int) = parse(raw, latencyMs, "isp")
    internal fun parseIpInfo(raw: String, latencyMs: Int) = parse(raw, latencyMs, "org")

    private fun parse(raw: String, latencyMs: Int, providerKey: String): EgressInfo? {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val ip = LocalNetworkOptions.address(obj.text("ip")) ?: return null
        val country = obj.text("country")
        val code = obj.text("country_code").ifBlank { if (country.length == 2) country else "" }
        val ispRaw = obj.text(providerKey).ifBlank { obj.text("organization") }
        return EgressInfo(
            ip = ip,
            country = country,
            regionOrCity = obj.text("city").ifBlank { obj.text("region") },
            isp = normalizeIsp(ispRaw),
            latencyMs = latencyMs,
            countryCode = code,
        )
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
            if (name.startsWith("tun") || name.startsWith("dummy") || name.startsWith("lo") ||
                name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("pdp")) continue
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
