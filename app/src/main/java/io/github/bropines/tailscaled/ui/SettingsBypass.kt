package io.github.bropines.tailscaled.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*

internal fun Context.controlMode() = ControlMode.fromFlags(
    GlobalSettings.isCPByeDpiEnabled(this), GlobalSettings.isCPProxyEnabled(this)
)

@Composable
internal fun controlModes(proxyHint: String? = null) = listOf(
    SettingsMode(stringResource(R.string.control_direct), Icons.Default.Language, stringResource(R.string.control_direct_desc)),
    SettingsMode(stringResource(R.string.control_byedpi), Icons.Default.Shield, stringResource(R.string.settings_byedpi_desc)),
    SettingsMode(stringResource(R.string.control_proxy), Icons.Default.SwapHoriz, stringResource(R.string.control_proxy_desc), setupHint = proxyHint)
)

@Composable
internal fun SettingsBypassPage(context: Context, initialTab: ControlMode? = null) {
    var active by remember(context) { mutableStateOf(context.controlMode()) }
    // Automation may change the mode while another tab is being edited.
    DisposableEffect(context) {
        val prefs = context.getSharedPreferences("tailsocks_global", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> active = context.controlMode() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val draft = remember(context) { ControlProxyDraft(context) }
    val target = rememberSettingTargetTitle()
    val destination = when (target) {
        stringResource(R.string.settings_control_proxy_title) -> ControlMode.PROXY
        stringResource(R.string.settings_byedpi_enable),
        stringResource(R.string.settings_byedpi_flags),
        stringResource(R.string.settings_byedpi_ipv6_disabled) -> ControlMode.BYEDPI
        else -> initialTab ?: active
    }
    var tab by remember(target) { mutableStateOf(destination) }
    val proxyHint = when {
        !draft.valid -> stringResource(R.string.control_proxy_setup)
        draft.dirty -> stringResource(R.string.control_proxy_unsaved)
        else -> null
    }
    ModeSelector(
        modes = controlModes(proxyHint),
        selectedMode = active.ordinal,
        settingsTab = tab.ordinal,
        onTab = { tab = ControlMode.entries[it] },
        onSwitch = { index ->
            val mode = ControlMode.entries[index]
            if (mode != ControlMode.PROXY || proxyHint == null) {
                GlobalSettings.setControlMode(context, mode)
                active = mode
                TailscaledService.requestApplySettings(context)
            }
        }
    )
    AnimatedContent(
        targetState = tab,
        transitionSpec = {
            val dir = if (targetState > initialState) 1 else -1
            (slideInHorizontally(softSpring()) { it / 4 * dir } + fadeIn(softSpring())) togetherWith
                (slideOutHorizontally(softSpring()) { -it / 4 * dir } + fadeOut(softSpring()))
        },
        label = "controlTab"
    ) { page ->
        when (page) {
            ControlMode.DIRECT -> SettingsCard(title = stringResource(R.string.control_direct)) {
                HelpText(stringResource(R.string.control_direct_help), lines = 4)
            }
            ControlMode.BYEDPI -> ByeDpiSettings(context)
            ControlMode.PROXY -> SettingsCard(title = stringResource(R.string.settings_control_proxy_title)) {
                if (active == ControlMode.PROXY) {
                    Text(
                        draft.savedEndpoint ?: stringResource(R.string.control_proxy_setup),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
                ControlProxyEditor(draft, active == ControlMode.PROXY) {
                    if (context.controlMode() == ControlMode.PROXY) TailscaledService.requestApplySettings(context)
                }
            }
        }
    }
    SettingsCardGap()
    Text(
        stringResource(R.string.control_shared),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
    )
    ControlPortCard()
    SettingsCardGap()
    NetmapCacheCard()
}

@Composable
private fun ByeDpiSettings(context: Context) {
    var flags by remember { mutableStateOf(GlobalSettings.getCPByeDpiFlags(context)) }
    var ipv6Disabled by remember { mutableStateOf(GlobalSettings.isCPByeDpiIpv6Disabled(context)) }
    val status = if (LocalInspectionMode.current) ByeDpiStatus.Stopped else ByeDpiProxy.status.collectAsState().value
    SettingsCard(title = stringResource(R.string.settings_tab_byedpi)) {
        val color = when (status) {
            is ByeDpiStatus.Active -> MaterialTheme.colorScheme.primary
            is ByeDpiStatus.Failed -> MaterialTheme.colorScheme.error
            ByeDpiStatus.Stopped -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        Row(
            Modifier.fillMaxWidth().settingAnchor(stringResource(R.string.settings_byedpi_enable)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(when (status) {
                is ByeDpiStatus.Active -> Icons.Default.CheckCircle
                is ByeDpiStatus.Failed -> Icons.Default.Warning
                ByeDpiStatus.Stopped -> Icons.Default.PauseCircle
            }, null, tint = color)
            Text(
                when (status) {
                    is ByeDpiStatus.Active -> {
                        val address = "${status.address.first}:${status.address.second}"
                        when {
                            status.ignored.isEmpty() -> stringResource(R.string.settings_byedpi_status_active, address)
                            status.builtIn -> stringResource(R.string.settings_byedpi_status_builtin, address)
                            else -> stringResource(R.string.settings_byedpi_status_ignored, address, status.ignored.joinToString(" "))
                        }
                    }
                    is ByeDpiStatus.Failed -> stringResource(R.string.settings_byedpi_status_failed, status.code)
                    ByeDpiStatus.Stopped -> stringResource(R.string.settings_byedpi_status_stopped)
                },
                color = color, style = MaterialTheme.typography.bodyMedium
            )
        }
        if (status is ByeDpiStatus.Active) ConnectionCopy("ByeDPI", "${status.address.first}:${status.address.second}")
        Spacer(Modifier.height(12.dp))
        SettingsEditItem(
            title = stringResource(R.string.settings_byedpi_flags),
            value = flags,
            icon = Icons.Default.Code,
            placeholder = ByeDpiFlags.DEFAULT
        ) {
            flags = it
            GlobalSettings.setCPByeDpiFlags(context, it)
            if (GlobalSettings.isCPByeDpiEnabled(context)) TailscaledService.requestApplySettings(context)
        }
        Spacer(Modifier.height(12.dp))
        SettingsSwitchItem(
            title = stringResource(R.string.settings_byedpi_ipv6_disabled),
            subtitle = stringResource(R.string.settings_byedpi_ipv6_disabled_desc),
            icon = Icons.Default.Dns,
            checked = ipv6Disabled
        ) {
            ipv6Disabled = it
            GlobalSettings.setCPByeDpiIpv6Disabled(context, it)
            if (GlobalSettings.isCPByeDpiEnabled(context)) TailscaledService.requestApplySettings(context)
        }
    }
}
