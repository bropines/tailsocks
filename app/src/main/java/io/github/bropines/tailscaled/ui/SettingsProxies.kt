package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import appctr.Appctr

/**
 * The Local proxies page's stored values, read once when Settings opens. [socks5] is read by
 * the Tunnel page as well (the VPN rows say where the proxy listens), so it lives here, with
 * the page that changes it, and the Tunnel page is handed it.
 */
@Stable
internal class SettingsProxiesState(context: Context, val accountName: String) {
    var socks5 by mutableStateOf(GlobalSettings.getString(context, "socks5", "127.0.0.1:48115"))
    var socks5User by mutableStateOf(GlobalSettings.getString(context, "socks5_user", ""))
    var socks5Pass by mutableStateOf(GlobalSettings.getString(context, "socks5_pass", ""))
    var httpProxy by mutableStateOf(GlobalSettings.getString(context, "httpproxy", ""))
    var httpAuth by mutableStateOf(GlobalSettings.isHttpProxyAuthEnabled(context))
    var lanAccessEnabled by mutableStateOf(GlobalSettings.isLanAccessEnabled(context))
    // The local proxies opened to the tailnet (Local proxies → Reachable from the tailnet).
    var tailnetOpen by mutableStateOf(TailnetReach.opened(context))
}

// C. Local proxies
@Composable
internal fun SettingsProxiesPage(env: SettingsPageEnv, state: SettingsProxiesState) {
    with(env) {
    with(state) {
        val (lanIp, tailnetIp) = rememberProxyAddresses()
        fun reachable(listener: TailnetListener) = tailnetIp.takeIf {
            proxyReachable(TailnetReach.net(context), listener, tailnetOpen, lanAccessEnabled)
        }
        SettingsCard(title = stringResource(R.string.settings_sect_socks5)) {
            if (Feature.CLIPBOARD_ACTIONS.offered() && localEndpoint(socks5) != null) {
                ConnectionCopy(
                    "SOCKS5", socks5, socks5User, socks5Pass,
                    proxyTabs = true, lan = lanIp.takeIf { lanAccessEnabled }, tailnet = reachable(TailnetListener.SOCKS5),
                    sagerAccount = accountName, modifier = Modifier.settingAnchor(stringResource(R.string.settings_socks5_address_title)),
                    onAddress = { socks5 = it; saveGlobalPref("socks5", it) },
                    onUser = { socks5User = it; saveGlobalPref("socks5_user", it) },
                    onPassword = { socks5Pass = it; saveGlobalPref("socks5_pass", it) }
                )
            } else {
                SettingsEditItem(stringResource(R.string.settings_socks5_address_title), socks5, Icons.Default.Language, onAction = { generateRandomLoopbackAddress() }, actionIcon = Icons.Default.Casino) { socks5 = it; saveGlobalPref("socks5", it) }
                SettingsEditItem(stringResource(R.string.settings_socks5_username_title), socks5User, Icons.Default.Person, onAction = { generateRandomString(8) }, actionIcon = Icons.Default.Casino) { socks5User = it; saveGlobalPref("socks5_user", it) }
                SettingsEditItem(stringResource(R.string.settings_socks5_password_title), socks5Pass, Icons.Default.Password, secret = true, onAction = { generateRandomString(12) }, actionIcon = Icons.Default.Casino) { socks5Pass = it; saveGlobalPref("socks5_pass", it) }
            }
            // Authentication takes both fields or neither, in every part of the
            // app; one alone is ignored, and saying so here beats a proxy that
            // quietly accepts anyone while the user believes it is locked.
            if (socks5User.isBlank() != socks5Pass.isBlank()) {
                Text(
                    stringResource(R.string.settings_socks5_auth_needs_both),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                )
            }
        }

        SettingsCardGap()

        SettingsCard(title = stringResource(R.string.settings_sect_http)) {
            val isHttpEnabled = httpProxy.isNotEmpty()
            SettingsSwitchItem(
                title = stringResource(R.string.settings_http_enable_title),
                subtitle = stringResource(R.string.settings_http_enable_desc),
                icon = Icons.Default.Http,
                checked = isHttpEnabled
            ) { enabled ->
                if (enabled) {
                    val defaultAddr = "127.0.0.1:8080"
                    httpProxy = defaultAddr
                    saveGlobalPref("httpproxy", defaultAddr)
                } else {
                    httpProxy = ""
                    saveGlobalPref("httpproxy", "")
                }
            }

            if (isHttpEnabled) {
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                HelpText(
                    stringResource(R.string.settings_http_desc),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 8.dp)
                )
                // The SOCKS5 card's user name and password, both or neither (patch 41). Off by
                // default: Android's own proxy settings cannot send them.
                val socksLogin = socks5User.isNotBlank() && socks5Pass.isNotBlank()
                SettingsSwitchItem(
                    title = stringResource(R.string.settings_http_auth_title),
                    subtitle = stringResource(if (socksLogin || httpAuth) R.string.settings_http_auth_desc else R.string.settings_http_auth_needs_socks),
                    icon = Icons.Default.Password,
                    checked = httpAuth,
                    enabled = socksLogin || httpAuth
                ) { on ->
                    httpAuth = on
                    saveGlobalPref("httpproxy_auth", on)
                }
                if (httpAuth && !socksLogin) {
                    Text(
                        stringResource(R.string.settings_http_auth_needs_socks),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                    )
                }
                val authProblem = if (httpAuth && socksLogin) GlobalSettings.httpProxyAuthProblem(socks5User, socks5Pass) else null
                if (authProblem != null) {
                    Text(
                        stringResource(R.string.settings_http_auth_mistake, stringResource(ServiceWatchdog.httpProxyAuthProblemText(authProblem))),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                    )
                }
                val useLogin = httpAuth && socksLogin && authProblem == null
                val addressTitle = stringResource(R.string.settings_http_address_title)
                if (Feature.CLIPBOARD_ACTIONS.offered() && localEndpoint(httpProxy) != null) {
                    ConnectionCopy(
                        "HTTP", httpProxy, if (useLogin) socks5User else "", if (useLogin) socks5Pass else "",
                        proxyTabs = true, lan = lanIp.takeIf { lanAccessEnabled }, tailnet = reachable(TailnetListener.HTTP_PROXY),
                        modifier = Modifier.settingAnchor(addressTitle),
                        onAddress = { httpProxy = it; saveGlobalPref("httpproxy", it) }
                    )
                } else {
                    SettingsEditItem(stringResource(R.string.settings_http_address_title), httpProxy, Icons.Default.Http, placeholder = "127.0.0.1:8080",
                        onAction = { generateRandomLoopbackAddress() }, actionIcon = Icons.Default.Casino
                    ) { httpProxy = it; saveGlobalPref("httpproxy", it) }
                }
            }
        }

        SettingsCardGap()

        // Last in the section on purpose, with the tailnet's card after it: the
        // switches here that expose the listeners above to other devices.
        SettingsCard(title = stringResource(R.string.settings_sect_lan)) {
            val socksHasAuth = socks5User.isNotEmpty() && socks5Pass.isNotEmpty()

            SettingsSwitchItem(
                title = stringResource(R.string.settings_lan_access_title),
                subtitle = stringResource(R.string.settings_lan_access_desc),
                icon = Icons.Default.Lan,
                checked = lanAccessEnabled
            ) { enabled ->
                lanAccessEnabled = enabled
                GlobalSettings.setLanAccessEnabled(context, enabled)
                if (ProxyState.isUserLetRunning(context)) {
                    val intent = Intent(context, TailscaledService::class.java).apply {
                        action = "RESTART_ACTION"
                    }
                    context.startService(intent)
                }
            }

            // Keep the switch stationary and reveal the addresses and warning as one block.
            AnimatedVisibility(
                visible = lanAccessEnabled,
                enter = expandVertically(tween(260), expandFrom = Alignment.Top),
                exit = shrinkVertically(tween(260), shrinkTowards = Alignment.Top)
            ) {
                Column(Modifier.fillMaxWidth()) {
                    // What is actually bound: the stored fields keep the user's own
                    // value, the wildcard is applied on top of it. One block per
                    // network, every host and host:port a tap away.
                    val ports = listOfNotNull(
                        NetAddr.port(GlobalSettings.getSocks5BindAddr(context))?.let { "SOCKS5" to it },
                        GlobalSettings.getHttpProxyBindAddr(context)
                            .takeIf { it.isNotEmpty() }?.let { a -> NetAddr.port(a)?.let { "HTTP" to it } },
                        NetAddr.port(GlobalSettings.getDnsProxyBindAddr(context))?.let { "DNS" to it }
                    )
                    // Where there is no clipboard to speak of — a television — an address is read off
                    // the screen and typed on another device: OK shows it large instead of copying it.
                    val copies = place(Feature.CLIPBOARD_ACTIONS) == Availability.OFFERED
                    var shownEndpoint by remember { mutableStateOf<String?>(null) }
                    LanEndpoints(
                        // The tailnet reaches these addresses only where Root Mode's interface carries
                        // it; in userspace networking the card below opens them to it one by one.
                        networks = listOfNotNull(
                            stringResource(R.string.settings_lan_endpoint_lan) to lanIp,
                            (stringResource(R.string.settings_lan_endpoint_tailnet) to tailnetIp)
                                .takeIf { TailnetReach.net(context) == ExposureNet.INTERFACE }
                        ),
                        ports = ports,
                        copies = copies,
                        onShow = { shownEndpoint = it }
                    )
                    shownEndpoint?.let { text ->
                        ValueDialog(
                            title = stringResource(R.string.settings_lan_access_title),
                            values = listOf(ShownValue(text, text, qr = false)),
                            strings = rememberShownValueStrings(),
                            onDismiss = { shownEndpoint = null }
                        )
                    }

                    if (!socksHasAuth) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f),
                                    shape = MaterialTheme.shapes.small
                                )
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.settings_lan_access_no_auth_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }
        }

        SettingsCardGap()

        // Which of them the tailnet may use (core/TailnetReach.kt); the password is the SOCKS5 card's.
        TailnetReachCard(
            open = tailnetOpen,
            onOpenChange = { tailnetOpen = it },
            tailnetIp = tailnetIp,
            socks5Login = socks5User.isNotBlank() && socks5Pass.isNotBlank(),
        ) {
            if (socks5User.isBlank()) {
                socks5User = generateRandomString(8)
                saveGlobalPref("socks5_user", socks5User)
            }
            socks5Pass = generateRandomString(12)
            saveGlobalPref("socks5_pass", socks5Pass)
        }
    }
    }
}


internal fun proxyReachable(net: ExposureNet, listener: TailnetListener, open: Set<TailnetListener>, lan: Boolean) =
    when (net) {
        ExposureNet.NETSTACK -> listener in open
        ExposureNet.VPN -> false
        ExposureNet.INTERFACE -> lan
    }

@Composable
internal fun rememberProxyAddresses(): Pair<String?, String?> {
    var addresses by remember { mutableStateOf<Pair<String?, String?>>(null to null) }
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(Unit) {
        val job = scope.launch {
            addresses = withContext(Dispatchers.IO) {
                val ips = runCatching { Appctr.getSelfIPs() }.getOrDefault("")
                NetAddr.lanIpv4() to ips.split(',').map { it.trim() }.firstOrNull { it.isNotEmpty() && ':' !in it }
            }
        }
        onPauseOrDispose { job.cancel() }
    }
    return addresses
}
