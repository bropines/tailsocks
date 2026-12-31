package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.interaction.collectIsPressedAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import appctr.Appctr

/**
 * The Tunnel page's VPN (TUN) values, read once when Settings opens. Root Mode's own state
 * is the page's, read each time it opens; the list of excluded apps is chosen on a screen
 * of its own, whose launcher the screen registers and hands to the page.
 */
@Stable
internal class SettingsTunnelState(context: Context) {
    var tunModeEnabled by mutableStateOf(GlobalSettings.isTunModeEnabled(context))
    var tunEngine by mutableStateOf(GlobalSettings.getTunEngine(context))
    var tunExcludedCIDRs by mutableStateOf(GlobalSettings.getTunExcludedCIDRs(context))
    var tunExcludedApps by mutableStateOf(GlobalSettings.getTunExcludedApps(context))
    var tunAppsInclude by mutableStateOf(GlobalSettings.isTunAppsInclude(context))
    var tunIncludedApps by mutableStateOf(GlobalSettings.getTunIncludedApps(context))
    var tunAddress by mutableStateOf(GlobalSettings.getTunAddress(context))
    var tunIpv6Enabled by mutableStateOf(GlobalSettings.isTunIpv6Enabled(context))
    var tunSwapInPlace by mutableStateOf(GlobalSettings.isTunSwapInPlace(context))
    var tunTransparent by mutableStateOf(GlobalSettings.getTunTransparent(context))
}

// B. Tunnel mode
//
// One three-way selector owns both mode keys. Proxy / VPN (TUN) / Root are
// mutually exclusive here: `tun_mode_enabled` and `root_mode_enabled` are
// never written true together. Root keeps the old carry-over — enabling it
// while TUN was on forces `root_tun_enabled`, so a user who had a tunnel
// keeps one, now the native kernel interface. Only the rows of the selected
// mode are composed, which is why the TUN rows no longer carry the
// "unavailable in Root mode" notes: in Root mode they are not there at all.
//
// withRoot: whether Root is among the modes to pick. It is wherever Root Mode is
// offered in its usual place; a device that keeps it for the advanced settings reaches
// this same page with it through Advanced → Root mode. A device that runs in Root Mode
// sees it either way: the mode in use is never hidden.
//
// socks5: the Local proxies page's SOCKS5 address, which the VPN rows name.

/** The one command a switch between the tunnel modes sends to [TailscaledService]. */
internal enum class ModeSwitchCommand { NONE, APPLY_SETTINGS, RESTART }

/**
 * Which command carries a switch from mode [from] to mode [to] (0 Proxy, 1 VPN, 2 Root).
 *
 * Exactly one per switch. A switch into or out of Root restarts the connection (only
 * while the user wants one — the caller checks that when it sends): the root daemon is
 * a separate process the bridge cannot reconfigure in place. Proxy <-> VPN is a settings
 * apply, which relaunches the daemon on or off the VpnService device.
 *
 * Root -> VPN used to send both: the restart from the Root teardown and an
 * APPLY_SETTINGS from writing the TUN key. The apply ran against the root daemon being
 * killed, then started the TUN; the restart's teardown stopped it a moment later and its
 * start established the tunnel again — two native TUN starts about a second apart, each
 * a VpnService establish and a daemon hand-over, and the two commands raced.
 */
internal fun modeSwitchCommand(from: Int, to: Int): ModeSwitchCommand = when {
    from == to -> ModeSwitchCommand.NONE
    from == 2 || to == 2 -> ModeSwitchCommand.RESTART
    else -> ModeSwitchCommand.APPLY_SETTINGS
}

@Composable
internal fun SettingsTunnelPage(
    env: SettingsPageEnv,
    state: SettingsTunnelState,
    socks5: String,
    excludedAppsLauncher: ActivityResultLauncher<Intent>,
    withRoot: Boolean,
) {
    with(env) {
    with(state) {
        var rootModeEnabled by remember { mutableStateOf(GlobalSettings.isRootModeEnabled(context)) }
        var rootTunEnabled by remember { mutableStateOf(GlobalSettings.isRootTunEnabled(context)) }
        var rootYieldLan by remember { mutableStateOf(GlobalSettings.isRootYieldLanEnabled(context)) }
        var serviceScriptInstalled by remember { mutableStateOf(false) }
        // Whether the installed copy is the one this build writes (RootBootScript).
        var serviceScript by remember { mutableStateOf(RootBootScript.State(RootBootScript.Status.ABSENT)) }
        var cliInstalled by remember { mutableStateOf(false) }
        var killDaemonOnStop by remember { mutableStateOf(GlobalSettings.shouldKillRootDaemonOnStop(context)) }
        var rootVpnBypass by remember { mutableStateOf(GlobalSettings.isRootVpnBypassEnabled(context)) }
        var rootTakeDevice by remember { mutableStateOf(GlobalSettings.isRootTakeDeviceAnyway(context)) }
        var rootDirectBoot by remember { mutableStateOf(GlobalSettings.isRootDirectBootEnabled(context)) }
        // What the service actually installed last time. It changes while this
        // screen is open — another VPN starts, ours yields — so it is watched
        // rather than read once. Shared is the middle case: the other client
        // bypasses some apps and we took the default route for those alone.
        var rootRoutingYielded by remember { mutableStateOf(GlobalSettings.isRootRoutingYielded(context)) }
        var rootRoutingShared by remember { mutableStateOf(GlobalSettings.isRootRoutingShared(context)) }
        var showTakeDeviceDialog by remember { mutableStateOf(false) }
        var showDirectBootDialog by remember { mutableStateOf(false) }
        var isRootBusy by remember { mutableStateOf(false) }
        // Whether the Root tab is shown: its rows read the boot script and the CLI over su
        // then, in any mode — they are set up before Root Mode is switched on now.
        val settingsTabProbe = remember { mutableStateOf(false) }

        DisposableEffect(Unit) {
            val prefs = context.getSharedPreferences("tailsocks_global", Context.MODE_PRIVATE)
            val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { store, key ->
                if (key == "root_routing_yielded") {
                    rootRoutingYielded = store.getBoolean("root_routing_yielded", false)
                }
                if (key == "root_routing_shared") {
                    rootRoutingShared = store.getBoolean("root_routing_shared", false)
                }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            rootRoutingYielded = prefs.getBoolean("root_routing_yielded", false)
            rootRoutingShared = prefs.getBoolean("root_routing_shared", false)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }

        // Root wins the display if an older install left both keys set; from the
        // first tap on, the selector keeps them exclusive.
        val selectedMode = if (rootModeEnabled) 2 else if (tunModeEnabled) 1 else 0

        // Probing these spawns a root shell, which must never run on the
        // composition thread — it blocks the UI until su answers.
        LaunchedEffect(rootModeEnabled, settingsTabProbe.value) {
            if (!rootModeEnabled && !settingsTabProbe.value) return@LaunchedEffect
            withContext(Dispatchers.IO) {
                val script = RootUtils.serviceScriptState(context)
                val cli = RootUtils.isTailscaleCliInstalled()
                withContext(Dispatchers.Main) {
                    serviceScript = script
                    serviceScriptInstalled = script.installed
                    cliInstalled = cli
                }
            }
        }

        if (showDirectBootDialog) {
            val strDbTitle = stringResource(R.string.settings_root_direct_boot_dialog_title)
            val strDbBody = stringResource(R.string.settings_root_direct_boot_dialog_body)
            val strDbConfirm = stringResource(R.string.settings_root_direct_boot_confirm)
            val strDbCancel = stringResource(R.string.settings_root_warning_dialog_cancel)
            val strDbOk = stringResource(R.string.settings_root_direct_boot_enabled)
            val strDbFail = stringResource(R.string.settings_root_direct_boot_failed)
            AppAlertDialog(
                onDismissRequest = { showDirectBootDialog = false },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(text = strDbTitle, style = MaterialTheme.typography.titleMedium)
                    }
                },
                text = { Text(text = strDbBody, style = MaterialTheme.typography.bodyMedium) },
                confirmButton = {
                    Button(
                        onClick = {
                            showDirectBootDialog = false
                            isRootBusy = true
                            scope.launch {
                                val (ok, scriptState) = withContext(Dispatchers.IO) {
                                    GlobalSettings.setRootDirectBootEnabled(context, true)
                                    val synced = RootUtils.syncDirectBootState(context, true)
                                    val script = RootUtils.serviceScriptState(context)
                                    if (script.status == RootBootScript.Status.OUTDATED) {
                                        RootUtils.setServiceScriptInstalled(context, true)
                                    }
                                    synced to RootUtils.serviceScriptState(context)
                                }
                                isRootBusy = false
                                serviceScript = scriptState
                                if (ok) {
                                    rootDirectBoot = true
                                    Toast.makeText(context, strDbOk, Toast.LENGTH_SHORT).show()
                                } else {
                                    GlobalSettings.setRootDirectBootEnabled(context, false)
                                    Toast.makeText(context, strDbFail, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    ) { Text(strDbConfirm) }
                },
                dismissButton = {
                    TextButton(onClick = { showDirectBootDialog = false }) { Text(strDbCancel) }
                }
            )
        }

        if (showTakeDeviceDialog) {
            // Strings resolved in the parent composition — see wrapContextWithLocale().
            val strTakeDeviceTitle = stringResource(R.string.settings_root_take_device_dialog_title)
            val strTakeDeviceBody = stringResource(R.string.settings_root_take_device_dialog_body)
            val strTakeDeviceConfirm = stringResource(R.string.settings_root_take_device_confirm)
            val strTakeDeviceCancel = stringResource(R.string.settings_root_warning_dialog_cancel)
            AppAlertDialog(
                onDismissRequest = { showTakeDeviceDialog = false },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = strTakeDeviceTitle,
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                },
                text = {
                    Text(
                        text = strTakeDeviceBody,
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showTakeDeviceDialog = false
                            rootTakeDevice = true
                            GlobalSettings.setRootTakeDeviceAnyway(context, true)
                            // The decision is read when routing is applied, and
                            // that only happens on a fresh run — APPLY_SETTINGS
                            // never reinstalls the rules.
                            if (rootModeEnabled && ProxyState.isUserLetRunning(context)) {
                                val intent = Intent(context, TailscaledService::class.java).apply { action = "RESTART_ACTION" }
                                context.startService(intent)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) {
                        Text(strTakeDeviceConfirm)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showTakeDeviceDialog = false }) {
                        Text(strTakeDeviceCancel)
                    }
                }
            )
        }

        val rootOffered = withRoot || rootModeEnabled
        // The mode whose settings are shown: the one in use, or the one a search landed on.
        // Picked apart from the mode in use — every mode is set up without switching to it.
        val target = rememberSettingTargetTitle()
        val tunTitles = tunSettingTitles()
        val rootTitles = rootSettingTitles()
        var settingsTab by remember {
            mutableIntStateOf(
                when {
                    target != null && target in tunTitles -> 1
                    target != null && target in rootTitles && rootOffered -> 2
                    else -> selectedMode
                }
            )
        }
        LaunchedEffect(settingsTab) { settingsTabProbe.value = settingsTab == 2 }

        ModeSelector(
            modes = tunnelModeOptions(context, rootOffered, isRootBusy),
            selectedMode = selectedMode,
            settingsTab = settingsTab,
            onTab = { settingsTab = it },
            onSwitch = { to ->
                if (!isRootBusy) scope.launch {
                    isRootBusy = true
                    try {
                        switchTunnelMode(context, to)
                        rootModeEnabled = GlobalSettings.isRootModeEnabled(context)
                        tunModeEnabled = GlobalSettings.isTunModeEnabled(context)
                        rootTunEnabled = GlobalSettings.isRootTunEnabled(context)
                        if (selectedMode == 2 && !rootModeEnabled) serviceScriptInstalled = false
                    } finally {
                        isRootBusy = false
                    }
                }
            }
        )

        // The settings slide in from the side of the tab picked, as pages do.
        androidx.compose.animation.AnimatedContent(
            targetState = settingsTab,
            transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                (androidx.compose.animation.slideInHorizontally(softSpring()) { it / 4 * dir } + androidx.compose.animation.fadeIn(softSpring())) togetherWith
                    (androidx.compose.animation.slideOutHorizontally(softSpring()) { -it / 4 * dir } + androidx.compose.animation.fadeOut(softSpring()))
            },
            label = "tunnelTab"
        ) { tab ->
        Column {
            if (tab == 0) {
                SettingsCard(title = stringResource(R.string.settings_tunnel_mode_proxy)) {
                    SettingsClickableItem(
                        title = stringResource(R.string.tunnel_proxy_listeners_title),
                        subtitle = stringResource(R.string.tunnel_proxy_listeners_desc, socks5.ifBlank { "127.0.0.1:48115" }),
                        icon = Icons.Default.SwapHoriz,
                        onClick = { open("proxies") }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                    HelpText(stringResource(R.string.tunnel_proxy_note), modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                }
            }

            if (tab == 1) {
                TunSettingsCard(
                    engine = tunEngine,
                    onEngineChange = {
                        tunEngine = it
                        saveGlobalPref("tun_engine", it)
                    },
                    socks5 = socks5,
                    onOpenProxies = { open("proxies") },
                    ipv6 = tunIpv6Enabled,
                    onIpv6Change = {
                        tunIpv6Enabled = it
                        saveGlobalPref("tun_ipv6_enabled", it)
                    },
                    tunAddress = tunAddress,
                    onTunAddressChange = {
                        tunAddress = it
                        saveGlobalPref("tun_address", it)
                    },
                    excludedCidrs = tunExcludedCIDRs,
                    onExcludedCidrsChange = {
                        tunExcludedCIDRs = it
                        saveGlobalPref("tun_excluded_cidrs", it)
                    },
                    excludedAppsCount = tunExcludedApps.size,
                    includedAppsCount = if (tunAppsInclude && tunIncludedApps.isNotEmpty()) tunIncludedApps.size else null,
                    onOpenExcludedApps = {
                        excludedAppsLauncher.launch(Intent(context, TunExcludedAppsActivity::class.java))
                    },
                    swapInPlace = tunSwapInPlace,
                    onSwapInPlaceChange = {
                        tunSwapInPlace = it
                        saveGlobalPref("tun_swap_in_place", it)
                    },
                    transparent = tunTransparent,
                    onTransparentChange = {
                        tunTransparent = it
                        saveGlobalPref("tun_transparent", it)
                    }
                )
            }

            if (tab == 2 && rootOffered) {

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .background(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                            shape = MaterialTheme.shapes.medium
                        )
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    HelpText(
                        stringResource(R.string.settings_root_banner_warning),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontWeight = FontWeight.Bold
                    )
                }

                SettingsCard(title = stringResource(R.string.settings_root_sect_title)) {
                    SettingsSwitchItem(
                        title = stringResource(R.string.settings_root_tun_title),
                        subtitle = if (rootTunEnabled)
                            stringResource(R.string.settings_root_tun_desc_native)
                            else stringResource(R.string.settings_root_tun_desc_proxy),
                        icon = Icons.Default.VpnLock,
                        checked = rootTunEnabled
                    ) { enabled ->
                        rootTunEnabled = enabled
                        val hadRouting = GlobalSettings.isRootRoutingInstalled(context)
                        GlobalSettings.setRootTunEnabled(context, enabled)
                        // Finishes even if Settings is left meanwhile (settingsWork).
                        val app = context.applicationContext
                        settingsWork.launch {
                            // Leaving native TUN drops tailscale0, so its policy
                            // routing has to go with it — the refresh loop no longer
                            // looks at Root Mode routing once this is off.
                            if (!enabled && hadRouting) {
                                RootUtils.cleanupTailscale0Routing()
                                GlobalSettings.setRootRoutingInstalled(app, false)
                                GlobalSettings.setRootRoutingYielded(app, false)
                                GlobalSettings.setRootRoutingShared(app, false)
                            }
                            if (rootModeEnabled && ProxyState.isUserLetRunning(app)) {
                                app.startService(Intent(app, TailscaledService::class.java).apply { action = "RESTART_ACTION" })
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))

                    // The same list TUN mode uses: in Root Mode it takes the app's
                    // uid out of the device-wide DNS redirect and off the exit node.
                    SettingsClickableItem(
                        title = stringResource(R.string.settings_tun_excluded_apps_title),
                        subtitle = stringResource(R.string.settings_tun_excluded_apps_desc, tunExcludedApps.size),
                        icon = Icons.Default.Apps
                    ) {
                        excludedAppsLauncher.launch(Intent(context, TunExcludedAppsActivity::class.java))
                    }

                    // Two ways the LAN stays on the real network while an exit node is
                    // on. The switch: the prefixes this device sits on become rules
                    // that hand them back to the platform (RootUtils.localReturnRulesInstall).
                    // The list, the same one TUN mode uses: throw routes in the daemon's
                    // table (RootUtils.localBypassRoutes), where a more specific accepted
                    // route still wins. The service watches both keys and re-applies.
                    AnimatedVisibility(visible = rootTunEnabled) {
                        Column {
                            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                            SettingsSwitchItem(
                                title = stringResource(R.string.settings_root_yield_lan_title),
                                subtitle = stringResource(R.string.settings_root_yield_lan_desc),
                                icon = Icons.Default.Router,
                                checked = rootYieldLan
                            ) { enabled ->
                                rootYieldLan = enabled
                                saveGlobalPref("root_yield_lan", enabled)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                            SettingsEditItem(
                                title = stringResource(R.string.settings_tun_excluded_cidrs_title),
                                value = tunExcludedCIDRs,
                                icon = Icons.Default.Block,
                                placeholder = "192.168.0.0/16, 10.0.0.0/8",
                                description = stringResource(R.string.settings_root_excluded_cidrs_desc),
                                onSave = {
                                    tunExcludedCIDRs = it
                                    saveGlobalPref("tun_excluded_cidrs", it)
                                }
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))

                    SettingsSwitchItem(
                        title = stringResource(R.string.settings_root_service_title),
                        subtitle = stringResource(R.string.settings_root_service_desc),
                        icon = Icons.Default.Build,
                        checked = serviceScriptInstalled,
                        enabled = !isRootBusy
                    ) { install ->
                        isRootBusy = true
                        scope.launch {
                            // Read back rather than assumed: the state shown is the file's.
                            val (success, state) = withContext(Dispatchers.IO) {
                                val ok = RootUtils.setServiceScriptInstalled(context, install)
                                ok to RootUtils.serviceScriptState(context)
                            }
                            isRootBusy = false
                            serviceScript = state
                            if (success) {
                                serviceScriptInstalled = install
                                Toast.makeText(context, context.getString(if (install) R.string.settings_root_service_script_installed else R.string.settings_root_service_script_removed), Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, context.getString(R.string.settings_root_service_script_failed), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    if (serviceScriptInstalled) {
                        val coroutineScope = rememberCoroutineScope()
                        val msgOk = stringResource(R.string.settings_root_script_reinstalled)
                        val msgFail = stringResource(R.string.error_generic, "reinstall failed")
                        var reinstallStatus by remember { mutableStateOf<String?>(null) }
                        var isReinstallOk by remember { mutableStateOf(true) }

                        BootScriptReinstallRow(
                            script = serviceScript,
                            reinstallStatus = reinstallStatus,
                            reinstallOk = isReinstallOk,
                            onReinstall = {
                                coroutineScope.launch(Dispatchers.IO) {
                                    val success = RootUtils.setServiceScriptInstalled(context, true)
                                    val state = RootUtils.serviceScriptState(context)
                                    withContext(Dispatchers.Main) {
                                        serviceScript = state
                                        isReinstallOk = success
                                        reinstallStatus = if (success) msgOk else msgFail
                                        Toast.makeText(context, if (success) msgOk else msgFail, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))

                        val msgDbOff = stringResource(R.string.settings_root_direct_boot_disabled)
                        val msgDbFail = stringResource(R.string.settings_root_direct_boot_failed)
                        SettingsSwitchItem(
                            title = stringResource(R.string.settings_root_direct_boot_title),
                            subtitle = stringResource(R.string.settings_root_direct_boot_desc),
                            icon = Icons.Default.Lock,
                            checked = rootDirectBoot,
                            enabled = !isRootBusy
                        ) { enabled ->
                            if (enabled) {
                                showDirectBootDialog = true
                            } else {
                                isRootBusy = true
                                scope.launch {
                                    val ok = withContext(Dispatchers.IO) {
                                        GlobalSettings.setRootDirectBootEnabled(context, false)
                                        RootUtils.syncDirectBootState(context, false)
                                    }
                                    isRootBusy = false
                                    if (ok) {
                                        rootDirectBoot = false
                                        Toast.makeText(context, msgDbOff, Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, msgDbFail, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))

                    SettingsSwitchItem(
                        title = stringResource(R.string.settings_root_cli_title),
                        subtitle = stringResource(R.string.settings_root_cli_desc),
                        icon = Icons.Default.Terminal,
                        checked = cliInstalled,
                        enabled = !isRootBusy
                    ) { install ->
                        isRootBusy = true
                        scope.launch {
                            val success = withContext(Dispatchers.IO) {
                                RootUtils.setTailscaleCliInstalled(context, install)
                            }
                            isRootBusy = false
                            if (success) {
                                cliInstalled = install
                                val message = if (install) {
                                    context.getString(R.string.settings_root_cli_installed, RootPaths.current.systemCli)
                                } else {
                                    context.getString(R.string.settings_root_cli_removed)
                                }
                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, context.getString(R.string.settings_root_cli_failed), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                    SettingsSwitchItem(
                        title = stringResource(R.string.settings_root_vpn_bypass_title),
                        subtitle = stringResource(R.string.settings_root_vpn_bypass_desc),
                        icon = Icons.Default.Shield,
                        checked = rootVpnBypass
                    ) { enabled ->
                        rootVpnBypass = enabled
                        GlobalSettings.setRootVpnBypassEnabled(context, enabled)
                        if (rootModeEnabled && ProxyState.isUserLetRunning(context)) {
                            val intent = Intent(context, TailscaledService::class.java).apply { action = "RESTART_ACTION" }
                            context.startService(intent)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))

                    // Taking the device breaks another app's tunnel, so switching it
                    // on asks first; giving the device back needs no confirmation.
                    SettingsSwitchItem(
                        title = stringResource(R.string.settings_root_take_device_title),
                        subtitle = stringResource(R.string.settings_root_take_device_desc),
                        icon = Icons.Default.PriorityHigh,
                        checked = rootTakeDevice
                    ) { enabled ->
                        if (enabled) {
                            showTakeDeviceDialog = true
                        } else {
                            rootTakeDevice = false
                            GlobalSettings.setRootTakeDeviceAnyway(context, false)
                            if (rootModeEnabled && ProxyState.isUserLetRunning(context)) {
                                val intent = Intent(context, TailscaledService::class.java).apply { action = "RESTART_ACTION" }
                                context.startService(intent)
                            }
                        }
                    }

                    // Three outcomes, and the override only silences the two that
                    // say we stepped aside. Shared answers first: it is the one the
                    // yield flag also claims, and it claims less than the truth.
                    if ((rootRoutingYielded || rootRoutingShared) && !rootTakeDevice) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            HelpText(
                                if (rootRoutingShared) stringResource(R.string.settings_root_shared_banner)
                                else stringResource(R.string.settings_root_yielded_banner)
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))

                    RootKillSwitchRow()

                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))

                    SettingsSwitchItem(
                        title = stringResource(R.string.settings_root_kill_daemon_title),
                        subtitle = stringResource(R.string.settings_root_kill_daemon_desc),
                        icon = Icons.Default.Dangerous,
                        checked = killDaemonOnStop
                    ) {
                        killDaemonOnStop = it
                        GlobalSettings.setKillRootDaemonOnStop(context, it)
                    }
                }
            }
        }
        }
    }
    }
}

/** The titles of the VPN (TUN) settings, which a search on this page opens the VPN tab for. */
@Composable
private fun tunSettingTitles(): Set<String> = setOf(
    stringResource(R.string.tun_engine_title),
    stringResource(R.string.settings_tun_swap_title),
    stringResource(R.string.settings_tun_uses_socks_title),
    stringResource(R.string.settings_tun_ipv6_title),
    stringResource(R.string.settings_tun_transparent_title),
    stringResource(R.string.settings_tun_address_title),
    stringResource(R.string.settings_tun_excluded_cidrs_title),
    stringResource(R.string.settings_tun_excluded_apps_title),
)

/** The titles of Root Mode's settings, for the Root tab. */
@Composable
private fun rootSettingTitles(): Set<String> = setOf(
    stringResource(R.string.settings_root_tun_title),
    stringResource(R.string.settings_root_yield_lan_title),
    stringResource(R.string.settings_root_service_title),
    stringResource(R.string.settings_root_direct_boot_title),
    stringResource(R.string.settings_root_cli_title),
    stringResource(R.string.settings_root_vpn_bypass_title),
    stringResource(R.string.settings_root_take_device_title),
    stringResource(R.string.settings_root_kill_daemon_title),
)

internal data class SettingsMode(
    val title: String,
    val icon: ImageVector,
    val description: String,
    val warning: String = description,
    val setupHint: String? = null,
    val danger: Boolean = false,
    val busy: Boolean = false,
)

@Composable
internal fun tunnelModeOptions(context: Context, rootOffered: Boolean, isRootBusy: Boolean): List<SettingsMode> {
    val foreignVpnActive = remember(context) {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            // A one-off look when the dialog opens; allNetworks is deprecated
            // only in favour of callbacks, which a dialog does not need.
            @Suppress("DEPRECATION")
            cm.allNetworks.any { n ->
                cm.getNetworkCapabilities(n)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
            } && !TunVpnService.isRunning
        }.getOrDefault(false)
    }
    return buildList {
        add(SettingsMode(
            stringResource(R.string.settings_tunnel_mode_proxy), Icons.Default.SwapHoriz,
            stringResource(R.string.settings_tunnel_mode_proxy_desc)
        ))
        add(SettingsMode(
            stringResource(R.string.settings_tunnel_mode_vpn), Icons.Default.VpnLock,
            stringResource(R.string.settings_tunnel_mode_vpn_desc),
            warning = stringResource(if (foreignVpnActive) R.string.settings_tun_warning_body_busy else R.string.settings_tun_warning_body)
        ))
        if (rootOffered) add(SettingsMode(
            stringResource(R.string.settings_tunnel_mode_root), Icons.Default.Security,
            stringResource(R.string.settings_tunnel_mode_root_desc),
            warning = stringResource(R.string.settings_root_warning_dialog_body),
            danger = true, busy = isRootBusy
        ))
    }
}

/** Browsing a tab never changes the active mode. Only a confirmed switch does. */
@Composable
internal fun ModeSelector(
    modes: List<SettingsMode>,
    selectedMode: Int,
    settingsTab: Int,
    onTab: (Int) -> Unit,
    onSwitch: (Int) -> Unit,
) {
    var asking by remember(selectedMode, modes.size) { mutableStateOf<Int?>(null) }
    val count = modes.size
    fun choose(i: Int) {
        if (i == selectedMode || modes[i].setupHint != null) onTab(i)
        else asking = i
    }
    ModeTileRow(Modifier.padding(bottom = 10.dp)) {
        for (i in 0 until count) {
            ModeTile(
                title = modes[i].title,
                icon = modes[i].icon,
                active = i == selectedMode,
                danger = modes[i].danger,
                busy = modes[i].busy,
                modifier = Modifier.weight(1f).settingAnchor(modes[i].title, shape = MaterialTheme.shapes.large),
                onClick = { choose(i) }
            )
        }
    }
    HelpText(modes[selectedMode].description, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 16.dp))

    Text(
        stringResource(R.string.tunnel_mode_settings_title),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
    )
    SlidingSegmentedChips(
        items = (0 until count).map { i ->
            SegmentedChipItem(
                modes[i].title, modes[i].icon,
                containerColor = if (modes[i].danger) MaterialTheme.colorScheme.errorContainer else null,
                contentColor = if (modes[i].danger) MaterialTheme.colorScheme.onErrorContainer else null
            )
        },
        selectedIndex = settingsTab.coerceAtMost(count - 1),
        onOptionSelected = onTab,
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        height = 40.dp
    )

    // A mode not in use: its settings are kept and take effect when it is switched on.
    AnimatedVisibility(visible = settingsTab != selectedMode) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Info, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                modes[settingsTab].setupHint ?: stringResource(R.string.tunnel_mode_inactive_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f).padding(vertical = 6.dp)
            )
            if (modes[settingsTab].setupHint == null) {
                TextButton(onClick = { choose(settingsTab) }) { Text(stringResource(R.string.tunnel_mode_switch_action)) }
            }
        }
    }

    asking?.let { to ->
        val mode = modes[to]
        ModeSwitchSheet(
            title = stringResource(R.string.tunnel_mode_switch_title, mode.title),
            icon = mode.icon,
            body = mode.warning,
            danger = mode.danger,
            onConfirm = { onTab(to); onSwitch(to) },
            onDismiss = { asking = null }
        )
    }
}

// Measure after dividing up the width: a translated label may wrap on just one tile.
@Composable
internal fun ModeTileRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

internal data class ModeChoice<T>(val value: T, val title: String, val icon: ImageVector)

/** Inline settings with one stored choice. A folder may be picked again. */
@Composable
internal fun <T> ModeTiles(
    title: String,
    choices: List<ModeChoice<T>>,
    selected: T,
    description: String,
    reselectable: T? = null,
    onSelect: (T) -> Unit,
) {
    Column(Modifier.fillMaxWidth().settingAnchor(title)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        ModeTileRow(Modifier.padding(vertical = 10.dp)) {
            choices.forEach { choice ->
                ModeTile(
                    title = choice.title,
                    icon = choice.icon,
                    active = selected == choice.value,
                    nested = true,
                    modifier = Modifier.weight(1f),
                    onClick = { if (selected != choice.value || choice.value == reselectable) onSelect(choice.value) }
                )
            }
        }
        HelpText(description)
    }
}

/**
 * One mode as a tile: its icon in a circle, its name, and — on the one in use — a filled
 * ground and an "Active" mark. Root's is in the error tones, as its warning is.
 */
@Composable
internal fun ModeTile(
    title: String,
    icon: ImageVector,
    active: Boolean,
    danger: Boolean = false,
    busy: Boolean = false,
    modifier: Modifier = Modifier,
    nested: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val container by androidx.compose.animation.animateColorAsState(
        when {
            active && danger -> scheme.errorContainer
            active -> scheme.primaryContainer
            else -> scheme.surfaceContainerHigh
        }, label = "modeTile"
    )
    val content = when {
        active && danger -> scheme.onErrorContainer
        active -> scheme.onPrimaryContainer
        else -> scheme.onSurfaceVariant
    }
    val accent = if (danger) scheme.error else scheme.primary
    val pressed = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val isPressed by pressed.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(if (isPressed) 0.95f else 1f, softSpring(), label = "modeTilePress")
    Surface(
        onClick = onClick,
        interactionSource = pressed,
        shape = MaterialTheme.shapes.large,
        color = container,
        border = if (active) null else BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = modifier
            .tvFocusRing(pressed, MaterialTheme.shapes.large)
            .fillMaxHeight()
            .heightIn(min = if (nested) 88.dp else 108.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .semantics { selected = active; role = androidx.compose.ui.semantics.Role.RadioButton }
    ) {
        // An engine may be chosen while VPN is off. Mark the preference without
        // claiming it is the active mode.
        if (nested && active) {
            Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.TopEnd) {
                Icon(Icons.Default.Check, null, tint = content, modifier = Modifier.size(16.dp))
            }
        }
        Column(
            Modifier.padding(horizontal = 8.dp, vertical = if (nested) 8.dp else 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                Modifier.size(if (nested) 34.dp else 40.dp).background(if (active) accent else accent.copy(alpha = 0.14f), androidx.compose.foundation.shape.CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (busy) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = if (active) scheme.onPrimary else accent)
                else Icon(icon, null, tint = if (active) (if (danger) scheme.onError else scheme.onPrimary) else accent, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.height(8.dp))
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                color = content,
                maxLines = if (nested) 2 else 1,
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 14.sp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                softWrap = nested
            )
            if (!nested) AnimatedVisibility(active) {
                Text(
                    stringResource(R.string.tunnel_mode_active),
                    style = MaterialTheme.typography.labelSmall,
                    color = content.copy(alpha = 0.8f),
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

/**
 * Switching to a mode, asked in a sheet: what it does, what it takes from the phone (the VPN
 * slot, root), and one button that switches. A bottom sheet rather than a dialog: it sits
 * under the thumb that tapped the tile, and is swiped away to change one's mind.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModeSwitchSheet(
    title: String,
    icon: ImageVector,
    body: String,
    danger: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val accent = if (danger) scheme.error else scheme.primary
    val confirmText = stringResource(R.string.tunnel_mode_switch_confirm)
    val cancelText = stringResource(R.string.settings_root_warning_dialog_cancel)
    AppModalSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier.size(56.dp).background(accent.copy(alpha = 0.15f), androidx.compose.foundation.shape.CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(28.dp))
            }
            Spacer(Modifier.height(12.dp))
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())
            )
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { onConfirm(); onDismiss() },
                colors = if (danger) ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError) else ButtonDefaults.buttonColors(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text(confirmText, fontWeight = FontWeight.Bold) }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text(cancelText) }
        }
    }
}
