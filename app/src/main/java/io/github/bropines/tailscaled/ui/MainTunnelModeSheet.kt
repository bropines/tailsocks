package io.github.bropines.tailscaled.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun currentTunnelMode(context: Context) = when {
    GlobalSettings.isRootModeEnabled(context) -> 2
    GlobalSettings.isTunModeEnabled(context) -> 1
    else -> 0
}

/** Both entry points send exactly one command for a live connection. */
internal suspend fun switchTunnelMode(context: Context, to: Int, serviceUp: Boolean = ProxyState.isUserLetRunning(context)): Boolean {
    val app = context.applicationContext
    val from = currentTunnelMode(app)
    val command = modeSwitchCommand(from, to)
    if (command == ModeSwitchCommand.NONE) return true
    if (to == 2 && !withContext(Dispatchers.IO) { RootUtils.isRootAvailable() }) {
        Toast.makeText(app, R.string.settings_root_access_unavailable, Toast.LENGTH_LONG).show()
        return false
    }
    val hadRouting = from == 2 && GlobalSettings.isRootRoutingInstalled(app)
    GlobalSettings.saveTunnelMode(app, to)
    if (command == ModeSwitchCommand.APPLY_SETTINGS) {
        if (serviceUp || ProxyState.isUserLetRunning(app)) TailscaledService.requestApplySettings(app)
        return true
    }
    val message = if (to == 2) R.string.settings_root_mode_enabled_toast else R.string.settings_root_mode_disabled_toast
    Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
    // Leaving the sheet must not interrupt handing the root daemon back to the app.
    settingsWork.launch {
        if (from == 2) {
            if (RootUtils.serviceScriptState(app).installed) RootUtils.setServiceScriptInstalled(app, false)
            RootUtils.stopRootDaemon("${app.filesDir.absolutePath}/tailscaled.sock", handBackTo = app)
            if (hadRouting) {
                GlobalSettings.setRootRoutingInstalled(app, false)
                GlobalSettings.setRootRoutingYielded(app, false)
                GlobalSettings.setRootRoutingShared(app, false)
            }
        }
        if (ProxyState.isUserLetRunning(app)) {
            app.startService(Intent(app, TailscaledService::class.java).setAction("RESTART_ACTION"))
        }
    }
    return true
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun MainTunnelModeSheet(serviceUp: Boolean, flags: MainConnectionFlags, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val current = if (flags.isRootEnabled) 2 else if (flags.isTunEnabled) 1 else 0
    var busy by remember { mutableStateOf(false) }
    val modes = tunnelModeOptions(context, Feature.ROOT_MODE.offered() || current == 2, busy)
    AppModalSheet(onDismissRequest = onDismiss) {
        TunnelModePicker(modes, current, busy) { target ->
            if (!busy) scope.launch {
                busy = true
                try {
                    if (switchTunnelMode(context, target, serviceUp)) onDismiss()
                } finally {
                    busy = false
                }
            }
        }
    }
}

@Composable
internal fun TunnelModePicker(modes: List<SettingsMode>, current: Int, busy: Boolean, onSwitch: (Int) -> Unit) {
    var target by remember(current, modes.size) { mutableIntStateOf(current) }
    val choice = modes[target]
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(stringResource(R.string.settings_cat_tunnel), style = MaterialTheme.typography.titleLarge)
        ModeTileRow {
            modes.forEachIndexed { index, mode ->
                ModeTile(mode.title, mode.icon, active = index == target, danger = mode.danger,
                    busy = mode.busy, nested = true, modifier = Modifier.weight(1f)) {
                    if (!busy) target = index
                }
            }
        }
        Text(if (current == target) choice.description else choice.warning,
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(
            enabled = current != target && !busy,
            onClick = { onSwitch(target) },
            modifier = Modifier.fillMaxWidth(),
            colors = if (choice.danger) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.buttonColors()
        ) { Text(stringResource(R.string.tunnel_mode_switch_confirm)) }
    }
}
