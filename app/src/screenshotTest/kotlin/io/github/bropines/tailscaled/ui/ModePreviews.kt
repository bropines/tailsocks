package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import io.github.bropines.tailscaled.core.ControlMode

@Preview(name = "compact-ru", device = "spec:width=360dp,height=1250dp,dpi=240", locale = "ru")
@Preview(name = "phone", device = "spec:width=411dp,height=1250dp,dpi=240")
annotation class ModeSizes

@Composable
private fun ModePreview(mode: ControlMode) = AdaptiveShowcase {
    Surface {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            SettingsBypassPage(LocalContext.current, mode)
        }
    }
}

@PreviewTest @ModeSizes @Composable
fun BypassDirect() = ModePreview(ControlMode.DIRECT)

@PreviewTest @ModeSizes @Composable
fun BypassByeDpi() = ModePreview(ControlMode.BYEDPI)

@PreviewTest @ModeSizes @Composable
fun BypassProxy() = ModePreview(ControlMode.PROXY)

@PreviewTest @ModeSizes @Composable
fun InterfaceTiles() = AdaptiveShowcase {
    Surface { DeviceInterfaceSetting(Modifier.padding(16.dp)) }
}

@PreviewTest @ModeSizes @Composable
fun MainTunnelPicker() = AdaptiveShowcase {
    Surface { TunnelModePicker(tunnelModeOptions(LocalContext.current, true, false), 1, false) {} }
}

@PreviewTest @ModeSizes @Composable
fun ActiveTunCard() = AdaptiveShowcase {
    Surface {
        StatusCard(
            state = "ACTIVE", isProcessing = false, isTunEnabled = true, isFullTunnel = true,
            modifier = Modifier.padding(16.dp), onToggle = {}
        )
    }
}
