package com.wisp.app.service

import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import com.wisp.app.WispApplication
import io.nekohasekai.libbox.RoutePrefix
import io.nekohasekai.libbox.RoutePrefixIterator
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import java.net.InetAddress

class WispVpnService : VpnService() {
    companion object {
        private const val TAG = "WispVpnService"
        const val ACTION_START = "com.wisp.app.action.START"
        const val ACTION_DISCONNECT = "com.wisp.app.action.DISCONNECT"
        const val EXTRA_EPOCH = "epoch"
    }

    private val graph get() = (application as WispApplication).graph
    @Volatile
    private var tunPfd: ParcelFileDescriptor? = null
    @Volatile
    var destroyed: Boolean = false
        private set

    override fun onCreate() {
        super.onCreate()
        destroyed = false
        graph.controller.onServiceCreated(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val epoch = intent.getLongExtra(EXTRA_EPOCH, -1L)
                if (!graph.controller.onServiceStartRequested(this, epoch)) {
                    stopSelfSafely()
                }
            }
            ACTION_DISCONNECT -> {
                graph.controller.disconnect()
                if (graph.controller.state.value.phase == ConnPhase.DISCONNECTED) {
                    shutdownService()
                }
            }
            else -> {
                graph.controller.disconnect()
                stopSelfSafely()
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        graph.controller.onSystemRevoked()
        super.onRevoke()
    }

    override fun onDestroy() {
        destroyed = true
        closeTun()
        graph.controller.onServiceDestroyed(this)
        super.onDestroy()
    }

    fun startForegroundSafe(notification: android.app.Notification) {
        try {
            startForeground(ConnectionNotification.NOTIFICATION_ID, notification)
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground: ${t.message}")
        }
    }

    fun updateNotification(notification: android.app.Notification) {
        if (destroyed) return
        runCatching {
            val manager = getSystemService(android.app.NotificationManager::class.java)
            manager?.notify(ConnectionNotification.NOTIFICATION_ID, notification)
        }
    }

    fun shutdownService() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { stopSelf() }
        graph.notifications.cancel()
    }

    fun stopSelfSafely() {
        graph.notifications.cancel()
        runCatching { stopSelf() }
    }

    fun closeTun() {
        val old = tunPfd
        tunPfd = null
        runCatching { old?.close() }
    }

    fun protectFd(fd: Int): Boolean = try {
        protect(fd)
    } catch (_: Throwable) {
        false
    }

    /**
     * Called by libbox through PlatformBridge on a Go thread when the TUN inbound starts.
     * Builds the VpnService interface, applies exactly one package list (CONTRACT §6.2) and
     * hands the fd back to the kernel. The ParcelFileDescriptor stays owned by this service.
     */
    fun openTunInternal(options: TunOptions): Int {
        if (prepare(this) != null) throw IllegalStateException("android: missing vpn permission")
        val builder = Builder()
            .setSession("Wisp")
            .setMtu(options.getMTU().coerceIn(1280, 9000))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        val inet4 = readPrefixes(options.getInet4Address())
        val inet6 = readPrefixes(options.getInet6Address())
        for (p in inet4) builder.addAddress(p.address(), p.prefix())
        for (p in inet6) builder.addAddress(p.address(), p.prefix())

        if (options.getAutoRoute()) {
            val dnsMode = options.getDNSMode()?.getValue() ?: "hijack"
            if (dnsMode != "disabled") {
                for (server in readStrings(options.getDNSServerAddress())) {
                    if (server.isNotBlank()) runCatching { builder.addDnsServer(server) }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val v4Routes = readPrefixes(options.getInet4RouteAddress())
                if (v4Routes.isNotEmpty()) {
                    for (p in v4Routes) builder.addRoute(p.address(), p.prefix())
                } else if (inet4.isNotEmpty()) {
                    builder.addRoute("0.0.0.0", 0)
                }
                val v6Routes = readPrefixes(options.getInet6RouteAddress())
                if (v6Routes.isNotEmpty()) {
                    for (p in v6Routes) builder.addRoute(p.address(), p.prefix())
                } else if (inet6.isNotEmpty()) {
                    builder.addRoute("::", 0)
                }
                for (p in readPrefixes(options.getInet4RouteExcludeAddress())) builder.excludeRoute(prefixToIpPrefix(p))
                for (p in readPrefixes(options.getInet6RouteExcludeAddress())) builder.excludeRoute(prefixToIpPrefix(p))
            } else {
                for (p in readPrefixes(options.getInet4RouteRange())) builder.addRoute(p.address(), p.prefix())
                for (p in readPrefixes(options.getInet6RouteRange())) builder.addRoute(p.address(), p.prefix())
            }

            val include = readStrings(options.getIncludePackage())
                .filter { it.isNotBlank() && it != packageName }
                .distinct()
            val exclude = readStrings(options.getExcludePackage())
                .filter { it.isNotBlank() && it != packageName }
                .distinct()
            if (include.isNotEmpty()) {
                var added = 0
                for (pkg in include) {
                    try {
                        builder.addAllowedApplication(pkg)
                        added++
                    } catch (_: Exception) {
                        // Uninstalled or unavailable package is ignored.
                    }
                }
                if (added == 0) {
                    throw IllegalStateException("E-APP-001: 没有可用的所选应用")
                }
            } else {
                runCatching { builder.addDisallowedApplication(packageName) }
                for (pkg in exclude) {
                    runCatching { builder.addDisallowedApplication(pkg) }
                }
            }
        }

        val pfd = builder.establish() ?: throw IllegalStateException("the application is not prepared or is revoked")
        val old = tunPfd
        tunPfd = pfd
        runCatching { old?.close() }
        return pfd.fd
    }

    private fun readStrings(iterator: StringIterator?): List<String> {
        val list = mutableListOf<String>()
        if (iterator == null) return list
        while (iterator.hasNext()) {
            val v = iterator.next()
            if (v != null) list += v
        }
        return list
    }

    private fun readPrefixes(iterator: RoutePrefixIterator?): List<RoutePrefix> {
        val list = mutableListOf<RoutePrefix>()
        if (iterator == null) return list
        while (iterator.hasNext()) {
            val p = iterator.next()
            if (p != null) list += p
        }
        return list
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun prefixToIpPrefix(p: RoutePrefix): android.net.IpPrefix =
        android.net.IpPrefix(InetAddress.getByName(p.address()), p.prefix())
}
