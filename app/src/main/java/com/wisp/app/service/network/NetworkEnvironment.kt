package com.wisp.app.service.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/** Seam over Android underlying network state so recovery logic is testable on the JVM. */
interface NetworkEnvironment {
    fun current(): NetworkSnapshot?
    /** Registers non-VPN network callbacks; returns an unregister action. */
    fun registerCallback(onChange: () -> Unit): () -> Unit
    fun hasFineLocationPermission(): Boolean
}

class AndroidNetworkEnvironment(private val context: Context) : NetworkEnvironment {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    override fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun current(): NetworkSnapshot? {
        val manager = cm ?: return null
        return runCatching {
            val preferred = manager.activeNetwork?.takeIf { isNonVpnInternet(it, manager) }
            val chosen: Network? = preferred ?: manager.allNetworks
                .filter { isNonVpnInternet(it, manager) }
                .maxByOrNull { score(it, manager) }
            chosen?.let { snapshot(it, manager) }
        }.getOrNull()
    }

    private fun isNonVpnInternet(network: Network, manager: ConnectivityManager): Boolean {
        val caps = manager.getNetworkCapabilities(network) ?: return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun score(network: Network, manager: ConnectivityManager): Int {
        val caps = manager.getNetworkCapabilities(network) ?: return 0
        var s = 0
        if (network == manager.activeNetwork) s += 32
        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) s += 8
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) s += 4
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) s += 3
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) s += 2
        return s
    }

    private fun snapshot(network: Network, manager: ConnectivityManager): NetworkSnapshot? {
        val caps = manager.getNetworkCapabilities(network) ?: return null
        val link = manager.getLinkProperties(network)
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
            else -> NetworkTransport.OTHER
        }
        val id = "${network.networkHandle}@${link?.interfaceName.orEmpty()}"
        return NetworkSnapshot(
            networkId = id,
            transport = transport,
            connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            ssid = if (transport == NetworkTransport.WIFI) readSsid(caps) else null,
            captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
        )
    }

    private fun readSsid(caps: NetworkCapabilities): String? {
        if (!hasFineLocationPermission()) return null
        if (Build.VERSION.SDK_INT >= 29) {
            val fromCaps = runCatching {
                (caps.transportInfo as? WifiInfo)?.let { NetworkPolicyRules.cleanSsid(it.ssid) }
            }.getOrNull()
            if (fromCaps != null) return fromCaps
        }
        return runCatching {
            val wm = context.applicationContext.getSystemService(WifiManager::class.java)
            NetworkPolicyRules.cleanSsid(wm?.connectionInfo?.ssid)
        }.getOrNull()
    }

    override fun registerCallback(onChange: () -> Unit): () -> Unit {
        val manager = cm ?: return {}
        var lastStructuralKey: String? = runCatching { current()?.changeKey }.getOrNull()
        fun emitIfChanged(force: Boolean = false) {
            val nextKey = runCatching { current()?.changeKey }.getOrNull()
            if (force || nextKey != lastStructuralKey) {
                lastStructuralKey = nextKey
                onChange()
            }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = notifyNonVpn(network, force = true)
            override fun onLost(network: Network) = emitIfChanged(force = true)
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                notifyNonVpn(network, capabilities, force = false)

            private fun notifyNonVpn(network: Network, knownCaps: NetworkCapabilities? = null, force: Boolean) {
                val caps = knownCaps ?: runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return
                emitIfChanged(force = force)
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val handler = Handler(Looper.getMainLooper())
        return runCatching {
            manager.registerNetworkCallback(request, callback, handler)
            val unregister: () -> Unit = {
                runCatching { manager.unregisterNetworkCallback(callback) }
            }
            unregister
        }.getOrDefault {}
    }
}
