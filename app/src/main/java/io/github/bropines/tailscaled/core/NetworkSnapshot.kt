package io.github.bropines.tailscaled.core

import android.net.ConnectivityManager
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * What the bridge's network monitors are told about this device's network.
 *
 * Android denies an app NETLINK_ROUTE, so netmon cannot list the interfaces
 * itself: the bridge's interface getter (appctr/netmon_android.go) reads the
 * list the app hands it, and the default route comes from the app too. Both
 * the daemon's service and tailcat's report through here.
 */
object NetworkSnapshot {
    /** The up, non-loopback interfaces that have an address, as the getter reads them. */
    fun interfacesJson(): String {
        val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
        return buildJsonArray {
            if (interfaces != null) {
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses?.toList().orEmpty().filterNot { it.isLoopbackAddress }
                        .mapNotNull { it.hostAddress }
                    if (addrs.isEmpty()) continue
                    addJsonObject {
                        put("name", iface.name)
                        putJsonArray("addresses") { addrs.forEach { add(it) } }
                        // Keep bare addresses for the daemon and setup. The bridge also
                        // needs the subnet to match a gateway to this interface.
                        putJsonObject("prefixLengths") {
                            for (entry in iface.interfaceAddresses.orEmpty()) {
                                val ip = entry.address?.hostAddress ?: continue
                                if (ip in addrs) put(ip, entry.networkPrefixLength.toInt())
                            }
                        }
                        put("up", iface.isUp)
                        put("mtu", iface.mtu)
                    }
                }
            }
        }.toString()
    }

    /** The interface of the active network, as the platform names it, or "". */
    fun defaultRouteInterface(cm: ConnectivityManager): String =
        runCatching { cm.getLinkProperties(cm.activeNetwork)?.interfaceName }.getOrNull().orEmpty()

    /**
     * The IPv4 gateway of the active network's default route, or "". netmon's
     * port mapper looks for the router there (UPnP, NAT-PMP, PCP); it cannot
     * read it from the kernel, because Android keeps the default route in a
     * table per network and the main table netmon reads has none.
     */
    fun defaultGateway(cm: ConnectivityManager): String = runCatching {
        cm.getLinkProperties(cm.activeNetwork)?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address && !it.gateway!!.isAnyLocalAddress }
            ?.gateway?.hostAddress
    }.getOrNull().orEmpty()
}
