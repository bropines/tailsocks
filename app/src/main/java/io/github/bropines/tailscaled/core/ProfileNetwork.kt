package io.github.bropines.tailscaled.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager

internal object ProfileNetwork {
    fun current(context: Context, readSsid: Boolean): NetworkLink? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(network) ?: return null
        // VPNs can expose their underlying transports. Do not guess during a handover.
        val transports = listOfNotNull(
            ProfileTransport.WIFI.takeIf { caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) },
            ProfileTransport.MOBILE.takeIf { caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) },
            ProfileTransport.ETHERNET.takeIf { caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) },
        )
        val transport = transports.singleOrNull() ?: return null
        val ssid = if (readSsid && transport == ProfileTransport.WIFI &&
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        ) {
            // Capabilities obtained outside a location-aware callback may have a redacted SSID.
            @Suppress("DEPRECATION")
            val name = runCatching {
                context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid
            }.getOrNull()
            wifiName(name)
        } else null
        return NetworkLink(transport, ssid).takeIf { cm.activeNetwork == network }
    }

    internal fun wifiName(raw: String?): String? =
        raw?.removeSurrounding("\"")?.takeUnless { it.isEmpty() || it == "<unknown ssid>" }
}
