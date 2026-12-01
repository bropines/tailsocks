package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import io.github.bropines.tailscaled.models.HealthWarning

// The exit node kill switch (core/ExitKillSwitch.kt): its settings in each state, and the
// warnings while it blocks and while names are asked directly.

@Composable
private fun State(name: String, settings: ExitNodeLossSettings) {
    Text(name, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
    ExitNodeLossRows(settings)
}

@Composable
private fun Page(content: @Composable () -> Unit) = Showcase {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) { content() }
}

@PreviewTest
@Preview(name = "en", widthDp = 411, locale = "en")
@Preview(name = "ru", widthDp = 411, locale = "ru")
@Preview(name = "ru-large-font", widthDp = 360, heightDp = 1500, locale = "ru", fontScale = 1.5f)
@Composable
fun ExitKillSwitchSettings() = Page {
    State("off (default)", ExitNodeLossSettings(autoDirect = true))
    State("on", ExitNodeLossSettings(killSwitch = true, directDns = true, autoDirect = true))
}

@PreviewTest
@Preview(name = "en", widthDp = 411, heightDp = 1100, locale = "en")
@Preview(name = "ru", widthDp = 411, heightDp = 1100, locale = "ru")
@Composable
fun ExitKillSwitchOtherStates() = Page {
    State("on, fallback DNS off", ExitNodeLossSettings(killSwitch = true, directDns = true, dnsRescue = false))
    State("on, allowed networks", ExitNodeLossSettings(killSwitch = true, allow = "192.168.1.0/24, fd00:1::/64"))
    State("Root Mode, its switch on", ExitNodeLossSettings(rootMode = true, rootSwitch = true))
    Text("Root card", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
    RootKillSwitchRow()
}

@PreviewTest
@Preview(name = "en", widthDp = 411, locale = "en")
@Preview(name = "ru", widthDp = 411, locale = "ru")
@Composable
fun ExitKillSwitchWarnings() = Showcase {
    val all = listOf(
        HealthWarning(code = "tailsocks-exit-guard", severity = "high"),
        HealthWarning(code = "tailsocks-exit-guard-dns", severity = "medium"),
    )
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(16.dp)) {
        HealthBanner(
            warnings = visibleWarnings(all, nowMs = 0),
            reconnecting = false, dnsHasFallback = true, onReconnectRelays = {}, onOpenBypass = {},
        )
        for (w in all) Text(
            healthText(w, true), Modifier.padding(top = 12.dp),
            color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodySmall
        )
    }
}

/** The main screen while the kill switch blocks: the card, the warning and the exit node line agree. */
@PreviewTest
@Preview(name = "en", device = "spec:width=411dp,height=891dp,dpi=420", locale = "en")
@Preview(name = "ru", device = "spec:width=411dp,height=891dp,dpi=420", locale = "ru")
@Composable
fun ExitKillSwitchMain() = AdaptiveShowcase(
    DemoTailnet.data.copy(healthJson = """[{"Code": "tailsocks-exit-guard", "Severity": "high", "BrokenSinceMs": 0}]""")
) {
    MainScreen(showAccountSwitcher = remember { mutableStateOf(false) })
}
