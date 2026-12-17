package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import kotlinx.coroutines.delay

internal fun copyUriHost(host: String): String =
    if (':' in host && !host.startsWith("[")) "[$host]" else host

internal fun localEndpoint(raw: String): String? {
    val port = NetAddr.port(raw)?.takeIf { it in 1..65535 } ?: return null
    if (':' !in raw || raw.any { it.isWhitespace() || it in "/@?#" }) return null
    return "${copyUriHost(NetAddr.dialableHost(raw))}:$port"
}

internal fun sagerLink(endpoint: String, user: String, pass: String, account: String): String {
    val auth = if (user.isNotBlank() && pass.isNotBlank())
        "${GlobalSettings.pctEncodeUserInfo(user)}:${GlobalSettings.pctEncodeUserInfo(pass)}@" else ""
    return "socks5://$auth$endpoint#${GlobalSettings.pctEncodeUserInfo("TAILSCALE ($account)")}"
}

internal class CopyPart(val label: String, val value: String, val sensitive: Boolean = false)

@Composable
private fun CopyAction(part: CopyPart, scope: String, modifier: Modifier = Modifier, compact: Boolean = false) {
    val context = LocalContext.current
    var tick by remember(part.label, part.value) { mutableIntStateOf(0) }
    if (tick != 0) LaunchedEffect(tick) { delay(1200); tick = 0 }
    val description = stringResource(R.string.action_copy) + " " + scope + " " + part.label
    val copy = {
        if (copyToClipboard(context, part.label, part.value,
                context.getString(R.string.copied_to_clipboard, part.label), sensitive = part.sensitive)) tick++
        Unit
    }
    val icon = if (tick == 0) Icons.Default.ContentCopy else Icons.Default.Check
    if (compact) {
        IconButton(onClick = copy) { Icon(icon, description, Modifier.size(19.dp)) }
    } else {
        OutlinedButton(
            onClick = copy, shape = MaterialTheme.shapes.medium,
            modifier = modifier.semantics { contentDescription = description },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
        ) {
            Text(part.label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(6.dp))
            Icon(icon, null, Modifier.size(16.dp))
        }
    }
}

@Composable
internal fun CopyIcon(label: String, value: String) {
    if (value.isNotBlank() && Feature.CLIPBOARD_ACTIONS.offered()) CopyAction(CopyPart(label, value), "", compact = true)
}

@Composable
internal fun CopyGrid(scope: String, parts: List<CopyPart>, modifier: Modifier = Modifier) {
    if (!Feature.CLIPBOARD_ACTIONS.offered()) return
    Column(modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (pair in parts.chunked(2)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (part in pair) CopyAction(part, scope, Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp))
            }
        }
    }
}

@Composable
internal fun ConnectionCopy(
    scope: String, address: String, user: String = "", password: String = "",
    lan: String? = null, tailnet: String? = null, sagerAccount: String? = null,
    webDav: Boolean = false, modifier: Modifier = Modifier
) {
    if (!Feature.CLIPBOARD_ACTIONS.offered()) return
    val endpoint = localEndpoint(address) ?: return
    val port = NetAddr.port(endpoint) ?: return
    val hosts = listOfNotNull(
        R.string.settings_sagernet_copy_local to NetAddr.host(endpoint),
        lan?.let { R.string.settings_lan_endpoint_lan to it },
        tailnet?.let { R.string.settings_lan_endpoint_tailnet to it }
    )
    var selected by rememberSaveable { mutableIntStateOf(R.string.settings_sagernet_copy_local) }
    val index = hosts.indexOfFirst { it.first == selected }
    val host = hosts.getOrNull(index)?.second
    Column(modifier) {
        if (hosts.size > 1 || index < 0) {
            Text(stringResource(R.string.copy_destination), style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(vertical = 6.dp))
            SlidingSegmentedChips(options = hosts.map { stringResource(it.first) }, selectedIndex = index.coerceAtLeast(0),
                onOptionSelected = { selected = hosts[it].first }, modifier = Modifier.fillMaxWidth())
        }
        if (host == null) {
            TextButton(onClick = { selected = hosts.first().first }) { Text(stringResource(R.string.copy_reset_local)) }
            return@Column
        }
        val target = "${copyUriHost(host)}:$port"
        val login = user.isNotBlank() && password.isNotBlank()
        val parts = mutableListOf(CopyPart(host, host), CopyPart(port.toString(), port.toString()))
        if (login) {
            parts += CopyPart(stringResource(R.string.copy_username), user, true)
            parts += CopyPart(stringResource(R.string.copy_password), password, true)
        }
        parts += CopyPart(stringResource(R.string.copy_endpoint), target)
        if (sagerAccount != null) parts += CopyPart("SagerNet", sagerLink(target, user, password, sagerAccount), login)
        if (webDav) parts += CopyPart("URL", "http://$target")
        CopyGrid(scope, parts)
    }
}
