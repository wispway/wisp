package com.wisp.app.corebridge

import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import io.nekohasekai.libbox.RoutePrefix
import io.nekohasekai.libbox.RoutePrefixIterator
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import java.net.InetAddress

internal fun VpnService.establishTun(options: TunOptions): ParcelFileDescriptor {
    if (VpnService.prepare(this) != null) throw IllegalStateException("android: missing vpn permission")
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
                if (server.isNotBlank()) builder.addDnsServer(server)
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

        val requested = readStrings(options.getIncludePackage())
        val include = requested
            .filter { it.isNotBlank() && it != packageName }
            .distinct()
        val exclude = readStrings(options.getExcludePackage())
            .filter { it.isNotBlank() && it != packageName }
            .distinct()
        if (requested.isNotEmpty()) {
            var added = 0
            for (pkg in include) {
                try {
                    builder.addAllowedApplication(pkg)
                    added++
                } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                    // Uninstalled or unavailable package is ignored.
                }
            }
            if (added == 0) {
                throw IllegalStateException("E-APP-001: 没有可用的所选应用")
            }
        } else {
            builder.addDisallowedApplication(packageName)
            for (pkg in exclude) {
                runCatching { builder.addDisallowedApplication(pkg) }
            }
        }
    }

    return builder.establish() ?: throw IllegalStateException("the application is not prepared or is revoked")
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
