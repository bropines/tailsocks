package io.github.bropines.tailscaled.ui

import android.content.Context
import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AltRoute
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.GppGood
import androidx.compose.material.icons.filled.Lan
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.ExitKillSwitch
import io.github.bropines.tailscaled.core.GlobalSettings
import io.github.bropines.tailscaled.core.AccountManager
import io.github.bropines.tailscaled.core.NetworkProfileStore
import io.github.bropines.tailscaled.core.ProxyState
import io.github.bropines.tailscaled.core.TailscaledService

/** Stores a switch of the kill switch and applies it live (falling back to restart on older daemons). */
private fun save(context: Context, key: String, on: Boolean) {
    GlobalSettings.setBoolean(context, key, on)
    restart(context)
}

private fun restart(context: Context) {
    if (ProxyState.isUserLetRunning(context)) {
        context.startService(Intent(context, TailscaledService::class.java).apply { action = "APPLY_SETTINGS" })
    }
}

/** What [ExitNodeLossRows] shows first; the previews pass their own. */
internal data class ExitNodeLossSettings(
    val rootMode: Boolean = false,
    val killSwitch: Boolean = false,
    val rootSwitch: Boolean = false,
    val dnsRescue: Boolean = true,
    val directDns: Boolean = false,
    val cgnat: Boolean = false,
    val allow: String = "",
    val autoDirect: Boolean = false,
) {
    companion object {
        fun stored(context: Context) = ExitNodeLossSettings(
            rootMode = GlobalSettings.isRootModeEnabled(context),
            killSwitch = GlobalSettings.getBoolean(context, ExitKillSwitch.KEY, false),
            rootSwitch = GlobalSettings.getBoolean(context, ExitKillSwitch.KEY_ROOT, false),
            dnsRescue = GlobalSettings.isDnsRescueEnabled(context),
            directDns = GlobalSettings.getBoolean(context, ExitKillSwitch.KEY_DNS, false),
            cgnat = ExitKillSwitch.isCgnatAllowed(context),
            allow = ExitKillSwitch.allowedNetworks(context),
            autoDirect = GlobalSettings.isExitNodeAutoDirect(context),
        )
    }
}

/**
 * What happens when the selected exit node cannot be used ([ExitKillSwitch]): the kill
 * switch of the proxy and VPN modes, its exceptions, and going direct automatically,
 * which the kill switch overrules. In Root Mode the first row says where its switch is.
 */
@Composable
internal fun ExitNodeLossRows(preview: ExitNodeLossSettings? = null) {
    val context = LocalContext.current
    val initial = remember { preview ?: ExitNodeLossSettings.stored(context) }
    val rootMode = initial.rootMode
    var killSwitch by remember { mutableStateOf(initial.killSwitch) }
    // Outside the branch that shows them: they keep their values while it is not there.
    var directDns by remember { mutableStateOf(initial.directDns) }
    var cgnat by remember { mutableStateOf(initial.cgnat) }
    var allow by remember { mutableStateOf(initial.allow) }
    var autoDirect by remember { mutableStateOf(initial.autoDirect) }
    val on = ExitKillSwitch.effective(rootMode, killSwitch, initial.rootSwitch)

    SettingsSwitchItem(
        title = stringResource(R.string.settings_kill_switch_title),
        subtitle = stringResource(if (rootMode) R.string.settings_kill_switch_in_root_desc else R.string.settings_kill_switch_desc),
        icon = Icons.Default.GppGood,
        checked = killSwitch,
        enabled = !rootMode
    ) {
        killSwitch = it
        save(context, ExitKillSwitch.KEY, it)
    }
    if (on) {
        val dnsRescue = initial.dnsRescue
        SettingsSwitchItem(
            title = stringResource(R.string.settings_kill_switch_dns_title),
            subtitle = stringResource(if (dnsRescue) R.string.settings_kill_switch_dns_desc else R.string.settings_kill_switch_dns_off_desc),
            icon = Icons.Default.Dns,
            // In force, not stored, as for going direct below.
            checked = ExitKillSwitch.directDns(directDns, dnsRescue),
            enabled = dnsRescue
        ) {
            directDns = it
            save(context, ExitKillSwitch.KEY_DNS, it)
        }
        SettingsSwitchItem(
            title = stringResource(R.string.settings_kill_switch_cgnat_title),
            subtitle = stringResource(R.string.settings_kill_switch_cgnat_desc),
            icon = Icons.Default.Lan,
            checked = cgnat
        ) {
            cgnat = it
            save(context, ExitKillSwitch.KEY_CGNAT, it)
        }
        val mistake = stringResource(R.string.settings_kill_switch_allow_mistake)
        SettingsEditItem(
            title = stringResource(R.string.settings_kill_switch_allow_title),
            value = allow,
            icon = Icons.Default.CallSplit,
            placeholder = "192.168.1.0/24, fd00:1::/64",
            description = stringResource(R.string.settings_kill_switch_allow_desc),
            error = { list -> ExitKillSwitch.allowProblem(list)?.let { mistake.format(it) } },
            note = stringResource(R.string.settings_kill_switch_allow_note)
        ) {
            val list = it.trim()
            if (list != allow) {
                allow = list
                GlobalSettings.setString(context, ExitKillSwitch.KEY_ALLOW, list)
                restart(context)
            }
        }
    }
    val revision by NetworkProfileStore.changes.collectAsState()
    val automatic = remember(context, preview, revision) {
        preview == null && NetworkProfileStore.read(context, AccountManager.activeId(context)).enabled
    }
    SettingsSwitchItem(
        title = stringResource(R.string.settings_exit_guard_auto_title),
        subtitle = when {
            on -> stringResource(R.string.settings_exit_guard_auto_off_desc)
            automatic -> stringResource(R.string.np_direct_disabled, stringResource(R.string.settings_cat_background), stringResource(R.string.np_title))
            else -> stringResource(R.string.settings_exit_guard_auto_desc)
        },
        icon = Icons.Default.AltRoute,
        // Keep the stored choice while either guard suppresses it.
        checked = ExitKillSwitch.autoDirect(autoDirect, on) && !automatic,
        enabled = !on && !automatic
    ) {
        GlobalSettings.setExitNodeAutoDirect(context, it)
        autoDirect = it
    }
}

/** Root Mode's own kill switch, on the Root card. */
@Composable
fun RootKillSwitchRow() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(GlobalSettings.getBoolean(context, ExitKillSwitch.KEY_ROOT, false)) }
    SettingsSwitchItem(
        title = stringResource(R.string.settings_kill_switch_root_title),
        subtitle = stringResource(R.string.settings_kill_switch_root_desc),
        icon = Icons.Default.GppGood,
        checked = on
    ) {
        on = it
        save(context, ExitKillSwitch.KEY_ROOT, it)
    }
}
