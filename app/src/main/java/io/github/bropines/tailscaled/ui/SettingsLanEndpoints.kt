package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R

/** Selecting a network changes only the addresses displayed here. TVs show values enlarged on OK. */
@Composable
internal fun LanEndpoints(
    networks: List<Pair<String, String?>>,
    ports: List<Pair<String, Int>>,
    copies: Boolean = true,
    onShow: (String) -> Unit
) {
    if (networks.isEmpty()) return
    var selected by rememberSaveable(networks.size) { mutableIntStateOf(0) }
    val index = selected.coerceIn(networks.indices)
    val (network, host) = networks[index]
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        if (networks.size > 1) {
            ConnectionTabs(networks.mapIndexed { i, (name, _) ->
                ModeChoice(i, name, if (i == 0) Icons.Default.Wifi else Icons.Default.Apps)
            }, index) { selected = it }
        }
        if (host == null) {
            Text(stringResource(R.string.settings_lan_endpoint_none),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        if (!copies) {
            TextButton(onClick = { onShow(host) }) { Text("$network   $host") }
            for ((name, port) in ports) {
                TextButton(onClick = { onShow("$host:$port") }) { Text("$name   $host:$port") }
            }
            return@Column
        }
        EndpointField(network, if (networks.size == 1) network else stringResource(R.string.admin_dev_action_ip),
            host, Modifier.fillMaxWidth(), edit = null)
        val portLabel = stringResource(R.string.settings_control_proxy_port)
        val endpointLabel = stringResource(R.string.copy_endpoint)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale
            val stacked = maxWidth < 270.dp * scale
            val portWidth = 48.dp + 48.dp * scale
            Column {
                for ((name, port) in ports) {
                    val endpoint = CopyPart(endpointLabel, "$host:$port")
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp).height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, if (stacked) Modifier.weight(1f) else Modifier.width(64.dp * scale),
                            style = MaterialTheme.typography.labelLarge)
                        CopyAction(CopyPart(portLabel, port.toString()), name,
                            Modifier.width(portWidth).fillMaxHeight(), caption = port.toString())
                        if (!stacked) CopyAction(endpoint, name, Modifier.weight(1f).fillMaxHeight(),
                            caption = endpointLabel, leading = Icons.Default.ContentCopy)
                    }
                    if (stacked) CopyAction(endpoint, name, Modifier.fillMaxWidth().padding(top = 4.dp),
                        caption = endpointLabel, leading = Icons.Default.ContentCopy)
                }
            }
        }
    }
}
