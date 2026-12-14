package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.DeviceOverride
import io.github.bropines.tailscaled.core.GlobalSettings

/**
 * Settings → Appearance → Interface: the interface this device gets — the one
 * it asks for, a handheld's, or a television's (core/DeviceProfile.kt).
 *
 * The television's can be turned on by hand anywhere, which is how it is tried
 * on a phone, and turned off on a television that would rather be a tablet.
 * The choice is applied as it is made: the theme of every open screen listens
 * for it (rememberDeviceClass) and rebuilds the screen for the other class, so
 * no activity is restarted — and Settings comes back at its list of sections.
 * Wherever the appearance settings end up on a television, this row has to
 * stay within reach — it is the way back.
 *
 * Laid out like the rows above it in the Appearance card, its own gap included.
 */
@Composable
fun DeviceInterfaceSetting(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var current by remember { mutableStateOf(GlobalSettings.getDeviceOverride(context)) }
    Box(modifier.padding(top = 12.dp, bottom = 8.dp)) {
        ModeTiles(
            title = stringResource(R.string.tv_interface_title),
            choices = listOf(
                ModeChoice(DeviceOverride.AUTO, stringResource(R.string.tv_interface_auto), Icons.Default.Devices),
                ModeChoice(DeviceOverride.HANDHELD, stringResource(R.string.tv_interface_handheld), Icons.Default.PhoneAndroid),
                ModeChoice(DeviceOverride.TV, stringResource(R.string.tv_interface_tv), Icons.Default.Tv),
            ),
            selected = current,
            description = stringResource(R.string.tv_interface_desc)
        ) { picked ->
            current = picked
            GlobalSettings.setDeviceOverride(context, picked)
        }
    }
}
