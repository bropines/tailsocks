package io.github.bropines.tailscaled.core

import android.net.ConnectivityManager
import appctr.Appctr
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

    // Read the interface and gateway from one LinkProperties object. Both
    // services share the same bridge, so serialize the entire read and publish.
    @Synchronized
    fun reportRoute(cm: ConnectivityManager): Route {
        val network = cm.activeNetwork
        val link = network?.let { cm.getLinkProperties(it) }
        val gateway = link?.routes?.firstOrNull {
            it.isDefaultRoute && it.gateway is java.net.Inet4Address && it.gateway?.isAnyLocalAddress == false
        }?.gateway?.hostAddress.orEmpty()
        val route = Route(network?.networkHandle, link?.interfaceName.orEmpty(), gateway)
        Appctr.setDefaultGateway(route.gateway)
        Appctr.setDefaultRouteInterface(route.name)
        return route
    }

    data class Route(val network: Long?, val name: String, val gateway: String)
    data class Report(val route: Route, val interfaces: String)

    private var published: Report? = null

    @Synchronized
    fun publish(cm: ConnectivityManager): Report {
        val report = Report(reportRoute(cm), interfacesJson())
        if (report != published) {
            Appctr.injectNetworkState(report.interfaces)
            published = report
        }
        return report
    }
}
