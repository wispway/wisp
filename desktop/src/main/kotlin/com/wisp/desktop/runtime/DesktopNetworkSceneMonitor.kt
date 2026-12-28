package com.wisp.desktop.runtime

import com.wisp.core.compile.ProxyMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

data class DesktopNetworkInfo(
    val wifiSsid: String? = null,
    val hasEthernet: Boolean = false,
) {
    val label: String
        get() = when {
            !wifiSsid.isNullOrBlank() -> "Wi-Fi: $wifiSsid"
            hasEthernet -> "有线网络"
            else -> "离线"
        }
}

/**
 * Lightweight Windows network environment detector for automatic Desktop Network Scenes.
 */
object DesktopNetworkSceneMonitor {

    internal fun parseNetshWifiSsid(output: String): String? {
        var connected = false
        var ssid: String? = null
        for (raw in output.lineSequence()) {
            val line = raw.trim()
            val sep = line.indexOf(':')
            if (sep <= 0) continue
            val key = line.substring(0, sep).trim()
            val value = line.substring(sep + 1).trim()
            if (key.equals("State", ignoreCase = true) || key == "状态") {
                connected = value.equals("connected", ignoreCase = true) || value.contains("已连接")
            } else if (key.equals("SSID", ignoreCase = true)) {
                ssid = value.takeIf { it.isNotBlank() }
            }
        }
        return if (connected) ssid else null
    }

    internal fun resolveSceneMode(
        info: DesktopNetworkInfo,
        wifiRules: Map<String, ProxyMode>,
        ethernetMode: ProxyMode?,
    ): Pair<String, ProxyMode>? {
        val ssid = info.wifiSsid?.trim()?.takeIf { it.isNotEmpty() }
        if (ssid != null) {
            val matched = wifiRules.entries.firstOrNull { it.key.equals(ssid, ignoreCase = true) }
            if (matched != null) return matched.key to matched.value
        }
        if (info.hasEthernet && ethernetMode != null) {
            return "有线网络" to ethernetMode
        }
        return null
    }

    suspend fun detectCurrentNetwork(): DesktopNetworkInfo = withContext(Dispatchers.IO) {
        val ssid = runCatching {
            val proc = ProcessBuilder("netsh", "wlan", "show", "interfaces")
                .redirectErrorStream(true)
                .start()
            val text = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (proc.waitFor(2500L, TimeUnit.MILLISECONDS)) parseNetshWifiSsid(text) else null
        }.getOrNull()

        val hasEth = runCatching {
            NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty().any { ni ->
                if (!ni.isUp || ni.isLoopback || ni.isVirtual) return@any false
                val name = "${ni.name} ${ni.displayName}".lowercase()
                if (name.contains("wi-fi") || name.contains("wireless") || name.contains("wlan") ||
                    name.contains("wintun") || name.contains("sing-box") || name.contains("vethernet") ||
                    name.contains("vmware") || name.contains("virtualbox")
                ) return@any false
                ni.inetAddresses.asSequence().any { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            }
        }.getOrDefault(false)

        DesktopNetworkInfo(wifiSsid = ssid, hasEthernet = hasEth)
    }
}
