package com.wisp.app.corebridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterface as LibboxNetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class SimpleStringIterator(private val items: List<String>) : StringIterator {
    private var index = 0
    override fun hasNext(): Boolean = index < items.size
    override fun len(): Int = items.size
    override fun next(): String = items[index++]
}

private class EmptyNetworkInterfaceIterator : NetworkInterfaceIterator {
    override fun hasNext(): Boolean = false
    override fun next(): LibboxNetworkInterface? = null
}

/**
 * Android implementation of the libbox platform callbacks.
 * TUN creation and socket protection are delegated to the live WispVpnService.
 */
class PlatformBridge(
    private val context: Context,
    private val openTunHandler: (TunOptions) -> Int,
    private val protectHandler: (Int) -> Boolean,
) : PlatformInterface {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()
    private val registered = AtomicBoolean(false)

    @Volatile
    private var interfaceListener: InterfaceUpdateListener? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = scheduleUpdate()
        override fun onLost(network: Network) = scheduleUpdate()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = scheduleUpdate()
    }

    private fun scheduleUpdate() {
        if (!registered.get()) return
        executor.execute { updateDefaultInterface() }
    }

    private fun updateDefaultInterface() {
        val listener = interfaceListener ?: return
        val cm = connectivity ?: return
        try {
            var best: Network? = null
            var bestScore = -1
            for (network in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                var score = 0
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) score += 8
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) score += 4
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) score += 3
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) score += 2
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) score += 1
                if (score > bestScore) {
                    bestScore = score
                    best = network
                }
            }
            val network = best
            if (network == null) {
                listener.updateDefaultInterface("", -1, false, false)
                return
            }
            val caps = cm.getNetworkCapabilities(network)
            val link = cm.getLinkProperties(network)
            val name = link?.interfaceName
            if (name.isNullOrBlank()) {
                listener.updateDefaultInterface("", -1, false, false)
                return
            }
            val index = try {
                NetworkInterface.getByName(name)?.index ?: -1
            } catch (_: Throwable) {
                -1
            }
            if (index < 0) {
                listener.updateDefaultInterface("", -1, false, false)
                return
            }
            val expensive = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
            val constrained = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) == false
            listener.updateDefaultInterface(name, index, expensive, constrained)
        } catch (_: Throwable) {
            runCatching { listener.updateDefaultInterface("", -1, false, false) }
        }
    }

    override fun openTun(options: TunOptions?): Int {
        if (options == null) throw IllegalStateException("android: missing tun options")
        return openTunHandler(options)
    }

    override fun autoDetectInterfaceControl(fd: Int) {
        protectHandler(fd)
    }

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        interfaceListener = listener
        if (registered.compareAndSet(false, true)) {
            try {
                connectivity?.registerDefaultNetworkCallback(networkCallback)
            } catch (_: Throwable) {
                registered.set(false)
            }
        }
        scheduleUpdate()
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        interfaceListener = null
        if (registered.compareAndSet(true, false)) {
            runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
        }
    }

    override fun getInterfaces(): NetworkInterfaceIterator = EmptyNetworkInterfaceIterator()

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String?,
        sourcePort: Int,
        destinationAddress: String?,
        destinationPort: Int,
    ): ConnectionOwner {
        val owner = ConnectionOwner()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sourceAddress != null && destinationAddress != null) {
                val uid = connectivity?.getConnectionOwnerUid(
                    ipProtocol,
                    InetSocketAddress(sourceAddress, sourcePort),
                    InetSocketAddress(destinationAddress, destinationPort),
                ) ?: Process.INVALID_UID
                if (uid != Process.INVALID_UID && uid >= 0) {
                    val packages = context.packageManager.getPackagesForUid(uid)?.toList() ?: emptyList()
                    owner.setUserId(uid)
                    owner.setUserName(packages.firstOrNull() ?: "")
                    owner.setProcessPath("")
                    owner.setAndroidPackageNames(SimpleStringIterator(packages))
                    return owner
                }
            }
        } catch (_: Throwable) {
        }
        owner.setUserId(-1)
        owner.setUserName("")
        owner.setProcessPath("")
        owner.setAndroidPackageNames(SimpleStringIterator(emptyList()))
        return owner
    }

    override fun includeAllNetworks(): Boolean = false
    override fun localDNSTransport(): LocalDNSTransport? = null
    override fun createBridge(options: BridgeOptions?): BridgeSession? = null
    override fun lookupSFTPServer(): String? = null
    override fun lookupUser(username: String?): PlatformUser? = null
    override fun openShellSession(
        user: PlatformUser?,
        command: String?,
        environ: StringIterator?,
        term: String?,
        rows: Int,
        cols: Int,
    ): ShellSession? = null
    override fun readSystemSSHHostKey(): String? = null
    override fun readWIFIState(): WIFIState? = null
    override fun registerMyInterface(name: String?) = Unit
    override fun sendNotification(notification: Notification?) = Unit
    override fun cancelNotification(identifier: String?, typeID: Int) = Unit
    override fun checkPlatformShell() = Unit
    override fun clearDNSCache() = Unit
    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) = Unit
    override fun startNeighborMonitor(listener: NeighborUpdateListener?) = Unit
    override fun tailscaleHostname(): String? = null
    override fun underAppStore(): Boolean = false
    override fun underNetworkExtension(): Boolean = false
    override fun usePlatformBridge(): Boolean = false
    override fun usePlatformShell(): Boolean = false
}
