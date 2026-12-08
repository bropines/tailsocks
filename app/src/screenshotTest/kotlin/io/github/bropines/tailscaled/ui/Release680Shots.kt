package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest

/*
 * The screens for the 6.8.0 release notes: the ping chart's four looks, the redrawn Logs
 * screen and the language list. Made-up devices and lines; English and Russian.
 * The map's Square scheme comes from TailnetMapPreviews (TailnetMapSquare).
 */

private const val PHONE = "spec:width=411dp,height=891dp,dpi=420"
private const val SHORT = "spec:width=411dp,height=640dp,dpi=420"

private val pingSamples = listOf(
    PeerPingState.Measured("14 ms", PeerPath.Direct("192.168.1.20:41641")),
    PeerPingState.Measured("12 ms", PeerPath.Direct("192.168.1.20:41641")),
    PeerPingState.Measured("38 ms", PeerPath.Direct("192.168.1.20:41641")),
    PeerPingState.Measured("96 ms", PeerPath.Derp("fra", "Frankfurt")),
    PeerPingState.Measured("71 ms", PeerPath.Derp("fra", "Frankfurt")),
    PeerPingState.Measured("22 ms", PeerPath.Direct("192.168.1.20:41641")),
    PeerPingState.Measured("17 ms", PeerPath.Direct("192.168.1.20:41641")),
    PeerPingState.Measured("164 ms", PeerPath.Derp("ams", "Amsterdam")),
    PeerPingState.Measured("41 ms", PeerPath.Direct("192.168.1.20:41641")),
    PeerPingState.Measured("15 ms", PeerPath.Direct("192.168.1.20:41641")),
    PeerPingState.Measured("13 ms", PeerPath.Direct("192.168.1.20:41641")),
    PeerPingState.Measured("19 ms", PeerPath.Direct("192.168.1.20:41641")),
)

@PreviewTest
@Preview(name = "en", device = PHONE, locale = "en")
@Preview(name = "ru", device = PHONE, locale = "ru")
@Composable
fun ReleasePingStyles() = Showcase {
    val words = peerPathWords()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(
                "bars" to androidx.compose.ui.res.stringResource(io.github.bropines.tailscaled.R.string.settings_ping_style_bars),
                "lines" to androidx.compose.ui.res.stringResource(io.github.bropines.tailscaled.R.string.settings_ping_style_lines),
                "dashed" to androidx.compose.ui.res.stringResource(io.github.bropines.tailscaled.R.string.settings_ping_style_dashed),
                "graph" to androidx.compose.ui.res.stringResource(io.github.bropines.tailscaled.R.string.settings_ping_style_graph),
            ).forEach { (style, label) ->
                Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                        Text("14 ms", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 8.dp))
                        PeerPingChart(pingSamples, words, "—", slots = pingSamples.size, style = style)
                    }
                }
            }
        }
    }
}

private val logLines680 = listOf(
    "14:02:11 [INFO] [CORE] Service starting: VPN mode, native engine",
    "14:02:12 [INFO] [TAILSCALE] Program starting: v1.106.4-tailsocks, Go 1.27.4",
    "14:02:12 [INFO] [TAILSCALE] magicsock: disco key = d:5d4f1e2a9b3c7e10",
    "14:02:13 [INFO] [TAILSCALE] control: client.Login(false, 0)",
    "14:02:14 [INFO] [TAILSCALE] magicsock: derp-12 connected; connGen=1",
    "14:02:14 [INFO] [TAILSCALE] magicsock: endpoints changed: 203.0.113.24:41641 (stun), 192.168.1.33:41641 (local)",
    "14:02:15 [INFO] [CORE] DNS: MagicDNS on, search domain tail4a2c9.ts.net",
    "14:02:16 [INFO] [TAILSCALE] magicsock: disco: node [n1Kx2] d:8a1b now using 192.168.1.20:41641 mtu=1360",
    "14:02:17 [WARN] [TAILSCALE] magicsock: disco: node [n7Qz7] d:31f0 ping timeout after 5s",
    "14:02:18 [INFO] [TAILSCALE] wg: [v2] [n2Pq9] - Sending keepalive packet",
    "14:02:28 [INFO] [TAILSCALE] wg: [v2] [n2Pq9] - Sending keepalive packet",
    "14:02:38 [INFO] [TAILSCALE] wg: [v2] [n2Pq9] - Sending keepalive packet",
    "14:02:39 [ERROR] [CORE] Taildrop: send of holiday-video.mp4 to ipad failed: no answer from the peer",
    "14:02:40 [INFO] [OTHER] DPI bypass: split the first TLS record for 3 hosts",
    "14:02:42 [INFO] [TAILSCALE] netcheck: report: udp=true v6=false derp=12 derpdist=12v4:24ms,4v4:41ms",
    "14:02:44 [INFO] [CORE] Taildrive: share entry name=Camera path=/storage/emulated/0/DCIM/Camera",
    "14:02:45 [INFO] [TAILSCALE] [v1] Accept: TCP{100.88.12.4:51595 > 100.101.34.12:5555} 64 tcp ok",
)

@PreviewTest
@Preview(name = "en", device = PHONE, locale = "en")
@Preview(name = "ru", device = PHONE, locale = "ru")
@Composable
fun ReleaseLogs() = ShowcaseData(DemoTailnet.data.copy(logLines = logLines680)) { LogsScreen(onBack = {}) }

@PreviewTest
@Preview(name = "en", device = SHORT, locale = "en")
@Preview(name = "ru", device = SHORT, locale = "ru")
@Composable
fun ReleaseLanguages() = Showcase {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(top = 20.dp)) {
            PickerSheetContent(
                title = androidx.compose.ui.res.stringResource(io.github.bropines.tailscaled.R.string.settings_lang_title),
                options = languageOptions(),
                selected = "ja",
                monospace = false,
            ) {}
        }
    }
}

@Composable
private fun ShowcaseData(data: DemoData, content: @Composable () -> Unit) =
    io.github.bropines.tailscaled.ui.theme.TailSocksTheme(appTheme = "dark", themePreset = "emerald", dynamicColorEnabled = false, amoledModeEnabled = true) {
        androidx.compose.runtime.CompositionLocalProvider(LocalDemo provides data) { content() }
    }
