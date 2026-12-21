package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The Background page's stored values, read once when Settings opens, as they always were. */
@Stable
internal class SettingsBackgroundState(context: Context) {
    var autoStart by mutableStateOf(GlobalSettings.isAutoStartEnabled(context))
    var hideFromRecents by mutableStateOf(GlobalSettings.isHideFromRecents(context))
    var autoReconnect by mutableStateOf(GlobalSettings.isAutoReconnectEnabled(context))
    var autoReconnectAttempts by mutableStateOf(GlobalSettings.getAutoReconnectAttempts(context).toString())
    var serviceWatchdog by mutableStateOf(GlobalSettings.isServiceWatchdogEnabled(context))
    var netmonMinutes by mutableIntStateOf(GlobalSettings.netmonMinutes(context))
    var sleepMode by mutableStateOf(SleepMode.of(context))
}

// G. Background & permissions
@Composable
internal fun SettingsBackgroundPage(env: SettingsPageEnv, state: SettingsBackgroundState) {
    with(env) {
    with(state) {
        SettingsCard(title = stringResource(R.string.settings_sect_service_perms)) {
            SettingsClickableItem(stringResource(R.string.settings_permissions_title), stringResource(R.string.settings_permissions_desc), Icons.Default.VerifiedUser) {
                context.startActivity(Intent(context, PermissionsActivity::class.java))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
            SettingsSwitchItem(stringResource(R.string.settings_autostart_title), stringResource(R.string.settings_autostart_desc), Icons.Default.PowerSettingsNew, autoStart) {
                GlobalSettings.setAutoStartEnabled(context, it)
                autoStart = it
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
            SettingsSwitchItem(stringResource(R.string.settings_hide_recents_title), stringResource(R.string.settings_hide_recents_desc), Icons.Default.VisibilityOff, hideFromRecents) {
                GlobalSettings.setHideFromRecents(context, it)
                hideFromRecents = it
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
            SettingsSwitchItem(
                stringResource(R.string.settings_auto_reconnect_title),
                stringResource(R.string.settings_auto_reconnect_desc),
                Icons.Default.Autorenew,
                autoReconnect
            ) {
                GlobalSettings.setAutoReconnectEnabled(context, it)
                autoReconnect = it
            }
            // Slides in under its switch, divider and all, rather than popping in.
            AnimatedVisibility(visible = autoReconnect) {
                Column {
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                    SettingsEditItem(
                        title = stringResource(R.string.settings_auto_reconnect_attempts_title),
                        value = autoReconnectAttempts,
                        icon = Icons.Default.Repeat
                    ) {
                        saveGlobalPref("auto_reconnect_attempts", it.filter { ch -> ch.isDigit() }.take(2))
                        // Read back rather than echoed: a cleared field falls back to the default,
                        // and the row shows that number instead of "Not set".
                        autoReconnectAttempts = GlobalSettings.getAutoReconnectAttempts(context).toString()
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
            SettingsSwitchItem(
                stringResource(R.string.settings_watchdog_title),
                stringResource(R.string.settings_watchdog_desc),
                Icons.Default.MonitorHeart,
                serviceWatchdog
            ) {
                GlobalSettings.setServiceWatchdogEnabled(context, it)
                serviceWatchdog = it
                if (it) {
                    ServiceWatchdog.schedule(context)
                    // Without "Alarms & reminders" the check still runs, only
                    // later and without the exemption that lets it start the
                    // service from the background. Ask exactly here, where the
                    // user just said they want the feature.
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                        !ServiceWatchdog.canScheduleExact(context)
                    ) {
                        val page = Intent(
                            android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            android.net.Uri.parse("package:${context.packageName}")
                        )
                        // A device without the page, or with a placeholder in its place, is told so.
                        if (!(context.canLaunch(page) && context.tryStartActivity(page))) {
                            Toast.makeText(context, context.getString(R.string.settings_watchdog_exact_error), Toast.LENGTH_LONG).show()
                        }
                    }
                } else ServiceWatchdog.cancel(context)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
            // What the connection does while the phone sleeps (core/SleepMode.kt).
            ModeTiles(
                title = stringResource(R.string.settings_keep_awake_title),
                choices = listOf(
                    ModeChoice(SleepMode.OFF, stringResource(R.string.settings_sleep_off), Icons.Default.Bedtime),
                    ModeChoice(SleepMode.PERIODIC, stringResource(R.string.tile_periodic), Icons.Default.Timer),
                    ModeChoice(SleepMode.ALWAYS, stringResource(R.string.settings_sleep_always), Icons.Default.BatteryFull),
                ),
                selected = sleepMode,
                description = stringResource(
                    when (sleepMode) {
                        SleepMode.OFF -> R.string.settings_sleep_off_desc
                        SleepMode.PERIODIC -> R.string.settings_sleep_periodic_desc
                        SleepMode.ALWAYS -> R.string.settings_force_bg_desc
                    }
                ),
                onSelect = { SleepMode.set(context, it); sleepMode = it },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
            ModeTiles(
                title = stringResource(R.string.netmon_interval_title),
                choices = GlobalSettings.NETMON_INTERVALS.map { minutes ->
                    ModeChoice(minutes, stringResource(R.string.remote_dur_minutes, minutes), when (minutes) {
                        10 -> Icons.Default.Timer
                        30 -> Icons.Default.Schedule
                        else -> Icons.Default.HourglassEmpty
                    })
                },
                selected = netmonMinutes,
                description = stringResource(R.string.netmon_interval_desc),
                onSelect = { GlobalSettings.setNetmonMinutes(context, it); netmonMinutes = it },
            )
        }
        SettingsCardGap()
        NetworkProfilesCard(env)
    }
    }
}
