package io.github.bropines.tailscaled.ui

import android.content.Context
import android.widget.Toast
import appctr.Appctr
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.AccountManager
import io.github.bropines.tailscaled.core.GlobalSettings
import io.github.bropines.tailscaled.core.NetAddr
import io.github.bropines.tailscaled.core.TailnetListener
import io.github.bropines.tailscaled.core.TailnetReach
import io.github.bropines.tailscaled.core.TailscaledService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Non-secret identity of the address the user saw when they pressed the action. */
internal data class ProxyShareTarget(val mode: ProxyWidgetMode, val hostPort: String, val accountId: String) {
    fun matches(current: ProxyEndpoint, activeId: String): Boolean =
        accountId.isNotBlank() && accountId == activeId && current.available &&
            hostPort.isNotBlank() && current.hostPort == hostPort
}

/** Re-read network and listener state on tap, including after a QR confirmation. */
internal suspend fun checkProxyTarget(context: Context, target: ProxyShareTarget): ProxyEndpoint? {
    val app = context.applicationContext
    val current = withContext(Dispatchers.IO) {
        val lan = GlobalSettings.isLanAccessEnabled(app)
        val tailnet = target.mode == ProxyWidgetMode.TAILNET && proxyReachable(
            TailnetReach.net(app), TailnetListener.SOCKS5, TailnetReach.opened(app), lan
        )
        val ip = if (tailnet) runCatching {
            if (Appctr.isRunning() && Appctr.getBackendState() == "Running") firstIpv4(Appctr.getSelfIPs()) else ""
        }.getOrDefault("") else ""
        resolveProxyEndpoint(
            mode = target.mode,
            configuredSocks5 = GlobalSettings.getString(app, "socks5", GlobalSettings.DEFAULT_SOCKS5),
            lanAccessEnabled = lan,
            lanIp = if (lan && target.mode == ProxyWidgetMode.LAN) NetAddr.lanIpv4() else null,
            tailnetIp = ip,
            tailnetReachable = tailnet,
        )
    }
    if (target.matches(current, AccountManager.activeId(app))) return current
    proxyTargetChanged(app)
    return null
}

internal suspend fun proxyTargetChanged(context: Context) {
    WidgetUpdates.request(context, force = true)
    withContext(Dispatchers.Main) {
        Toast.makeText(TailscaledService.localized(context), R.string.proxy_target_changed, Toast.LENGTH_SHORT).show()
    }
}
