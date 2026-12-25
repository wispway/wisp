package com.wisp.app.corebridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.LinkProperties
import android.system.OsConstants
import io.nekohasekai.libbox.Libbox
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class SimpleStringIterator(private val items: List<String>) : StringIterator {
    private var index = 0
    override fun hasNext(): Boolean = index < items.size
    override fun len(): Int = items.size
    override fun next(): String = items[index++]
}

private class Interfaces(private val items: Iterator<LibboxNetworkInterface>) : NetworkInterfaceIterator {
    override fun hasNext() = items.hasNext()
    override fun next() = items.next()
}

/** A reconnect can reuse both the interface name and index. Loss is a real update, too. */
internal class InterfaceReports(private val send: (String, Int, Boolean, Boolean) -> Unit) {
    private data class Link(val handle: Long, val name: String, val index: Int, val metered: Boolean, val restricted: Boolean)
    private var last: Link? = null

    fun update(handle: Long, name: String, index: Int, metered: Boolean, restricted: Boolean) {
        val next = Link(handle, name, index, metered, restricted)
        if (next == last) return
        send(name, index, metered, restricted)
        last = next
    }

    fun lost() = update(0, "", -1, false, false)
}

/**
 * Android implementation of the libbox platform callbacks.
 * TUN creation and socket protection are delegated to the live WispVpnService.
 */
class PlatformBridge(
    private val context: Context,
    private val vpn: android.net.VpnService?,
    private val attachTun: (android.os.ParcelFileDescriptor) -> Int,
    private val protectHandler: (Int) -> Boolean,
) : PlatformInterface {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    // Reload reuses this bridge, but a reconnect creates a new one. Keep one worker per process.
    private companion object {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "wisp-network") }
    }
    private val registered = AtomicBoolean(false)
    private val physicalRegistered = AtomicBoolean(false)
    private val trackedNetworks = ConcurrentHashMap<Network, Pair<NetworkCapabilities?, LinkProperties?>>()

    @Volatile
    private var interfaceReports: InterfaceReports? = null

    // A change in the system default is not a physical disconnect. Only the NOT_VPN
    // subscription owns the cache; the default callback just requests re-selection.
    private val defaultNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = scheduleUpdate()
        override fun onLost(network: Network) = scheduleUpdate()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = scheduleUpdate()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = scheduleUpdate()
    }

    private val physicalNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val prev = trackedNetworks[network]
            val caps = prev?.first
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return
            trackedNetworks[network] = caps to linkProperties
            scheduleUpdate()
        }
        override fun onLost(network: Network) {
            if (trackedNetworks.remove(network) != null) scheduleUpdate()
        }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
            val prev = trackedNetworks[network]
            trackedNetworks[network] = capabilities to prev?.second
            scheduleUpdate()
        }
    }

    private fun scheduleUpdate() {
        if (!registered.get()) return
        executor.execute { updateDefaultInterface() }
    }

    private fun snapshotNetworks(cm: ConnectivityManager): List<Triple<Network, NetworkCapabilities, LinkProperties?>> {
        if (trackedNetworks.isNotEmpty()) {
            val out = ArrayList<Triple<Network, NetworkCapabilities, LinkProperties?>>(trackedNetworks.size)
            for ((net, pair) in trackedNetworks) {
                val caps = pair.first ?: cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                out += Triple(net, caps, pair.second ?: cm.getLinkProperties(net))
            }
            if (out.isNotEmpty()) return out
        }
        @Suppress("DEPRECATION")
        return cm.allNetworks.mapNotNull { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            Triple(network, caps, cm.getLinkProperties(network))
        }
    }

    private fun updateDefaultInterface() {
        val reports = interfaceReports ?: return
        val cm = connectivity ?: return
        try {
            val preferred = cm.activeNetwork
            var best: Triple<Network, NetworkCapabilities, LinkProperties?>? = null
            var bestScore = -1
            for (entry in snapshotNetworks(cm)) {
                val (network, caps, _) = entry
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                var score = if (network == preferred) 32 else 0
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) score += 8
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) score += 4
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) score += 3
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) score += 2
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) score += 1
                if (score > bestScore) {
                    bestScore = score
                    best = entry
                }
            }
            val (network, caps, link) = best ?: return reports.lost()
            val name = link?.interfaceName
            if (name.isNullOrBlank()) return reports.lost()
            val index = try {
                NetworkInterface.getByName(name)?.index ?: -1
            } catch (_: Throwable) {
                -1
            }
            if (index < 0) return reports.lost()
            val expensive = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            val constrained = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            reports.update(network.networkHandle, name, index, expensive, constrained)
        } catch (_: Throwable) {
            runCatching { reports.lost() }
        }
    }

    override fun openTun(options: TunOptions?): Int {
        val service = vpn ?: throw IllegalStateException("android: isolated probe has no tun")
        if (options == null) throw IllegalStateException("android: missing tun options")
        return attachTun(service.establishTun(options))
    }

    override fun autoDetectInterfaceControl(fd: Int) {
        check(protectHandler(fd)) { "无法保护 VPN 出站套接字" }
    }

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        interfaceReports = listener?.let { InterfaceReports(it::updateDefaultInterface) }
        if (registered.compareAndSet(false, true)) {
            try {
                connectivity?.registerDefaultNetworkCallback(defaultNetworkCallback)
            } catch (e: Exception) {
                registered.set(false)
                interfaceReports = null
                throw e
            }
        }
        if (physicalRegistered.compareAndSet(false, true)) {
            val req = android.net.NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            runCatching { connectivity?.registerNetworkCallback(req, physicalNetworkCallback) }
                .onFailure { physicalRegistered.set(false) }
        }
        scheduleUpdate()
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        interfaceReports = null
        trackedNetworks.clear()
        if (registered.compareAndSet(true, false)) {
            runCatching { connectivity?.unregisterNetworkCallback(defaultNetworkCallback) }
        }
        if (physicalRegistered.compareAndSet(true, false)) {
            runCatching { connectivity?.unregisterNetworkCallback(physicalNetworkCallback) }
        }
    }

    // libbox resolves the index reported by updateDefaultInterface against this snapshot.
    override fun getInterfaces(): NetworkInterfaceIterator {
        val cm = checkNotNull(connectivity)
        val items = snapshotNetworks(cm).mapNotNull { (_, caps, link) ->
            if (link == null) return@mapNotNull null
            val name = link.interfaceName ?: return@mapNotNull null
            val iface = runCatching { NetworkInterface.getByName(name) }.getOrNull() ?: return@mapNotNull null
            val addresses = link.linkAddresses.mapNotNull { prefix ->
                prefix.address.hostAddress?.substringBefore('%')?.let { "$it/${prefix.prefixLength}" }
            }
            val gateways = link.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway?.hostAddress }
            LibboxNetworkInterface().apply {
                setIndex(iface.index)
                setName(name)
                setMTU(runCatching { iface.mtu }.getOrDefault(0))
                setFlags(if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                    OsConstants.IFF_UP or OsConstants.IFF_RUNNING else 0)
                setType(when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                    else -> Libbox.InterfaceTypeOther
                })
                setMetered(!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                setAddresses(SimpleStringIterator(addresses))
                setDNSServer(SimpleStringIterator(link.dnsServers.mapNotNull { it.hostAddress }))
                setGateway(SimpleStringIterator(gateways))
            }
        }
        return Interfaces(items.iterator())
    }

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
