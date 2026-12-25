package com.wisp.app.service.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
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
        val handler = Handler(Looper.getMainLooper())
        // Query the chosen link after the callback returns, not while Android is updating it.
        var last = current()
        var topologyChanged = false
        val refresh = Runnable {
            val next = current()
            if (topologyChanged || next != last) {
                topologyChanged = false
                last = next
                onChange()
            }
        }
        // onLost may precede removal from allNetworks. Reconcile once after the OS settles,
        // even if the first snapshot still showed the old network and no further callback arrives.
        val reconcile = Runnable { refresh.run() }
        val callback = object : ConnectivityManager.NetworkCallback() {
            private fun schedule(structural: Boolean = false) {
                if (structural) {
                    topologyChanged = true
                    handler.removeCallbacks(reconcile)
                    handler.postDelayed(reconcile, 300L)
                }
                handler.removeCallbacks(refresh)
                handler.post(refresh)
            }
            override fun onAvailable(network: Network) = schedule(structural = true)
            override fun onLost(network: Network) = schedule(structural = true)
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = schedule()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = schedule()
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        return runCatching {
            manager.registerNetworkCallback(request, callback, handler)
            val unregister: () -> Unit = {
                runCatching { manager.unregisterNetworkCallback(callback) }
                handler.removeCallbacks(refresh)
                handler.removeCallbacks(reconcile)
            }
            unregister
        }.getOrDefault {}
    }
}
