package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import appctr.Appctr
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SharePairing(
    state: ShareReply, known: Map<String, String>, enabled: Boolean, revision: Int,
    change: (String) -> Unit, trust: (SharePair) -> Unit,
    scanned: String?, consumed: () -> Unit,
    nearby: List<ShareNeighbor> = emptyList(), searching: Boolean = false, refresh: () -> Unit = {}
) {
    val context = LocalContext.current
    var show by remember { mutableStateOf("") }
    var candidate by remember(state.self, state.lanIP) { mutableStateOf<SharePair?>(null) }
    var input by remember { mutableStateOf("") }
    var problem by remember { mutableIntStateOf(0) }
    var addresses by remember { mutableStateOf(emptyList<String>()) }
    var manual by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    val lan = state.lanIP.isNotEmpty() && state.lanFingerprint.isNotEmpty()
    val guarded = ExitKillSwitch.isOn(context)
    LaunchedEffect(revision) {
        addresses = withContext(Dispatchers.IO) {
            runCatching { AppJson.decodeFromString<List<String>>(Appctr.sharePhysicalAddressesJSON()) }.getOrDefault(emptyList())
        }.filter { SharePair.privateIP(it) }
    }
    fun review(value: String) {
        val pair = SharePair.parse(value.trim())
        val valid = pair != null && if (pair.lan) lan && pair.id != "lan:" + state.lanIP
            else state.route != "lan" && pair.id in known && pair.id != state.self
        candidate = if (valid) pair else null
        problem = if (valid) 0 else R.string.ts_bad_code
    }
    val scan = rememberQrScanner { review(it) }
    if (show.isNotEmpty()) QrSheet(stringResource(R.string.tailshare), show, onDismiss = { show = "" })
    LaunchedEffect(scanned) {
        if (scanned != null) {
            input = scanned
            review(scanned)
            consumed()
        }
    }
    NearbyDevices(nearby, searching) { review(SharePair(it.id, it.fingerprint).code()) }
    TaildropSectionHeading(stringResource(R.string.ts_pairing), null)
    ShareTiles(listOf(
        ShareTile(Icons.Default.QrCodeScanner, R.string.ts_scan_short) { scan() },
        ShareTile(Icons.Default.QrCode, R.string.ts_my_qr) {
            if (state.route != "lan") show = SharePair(state.self, state.fingerprint).code()
            else if (lan) show = SharePair("lan:" + state.lanIP, state.lanFingerprint).code()
            else problem = R.string.ts_route_off
        }
    ), columns = 2)
    TaildropMutedLine(stringResource(R.string.ts_pair_instructions), Icons.Default.Info)
    ShareFold(stringResource(R.string.ts_pair_link), Icons.Default.Link) {
        OutlinedTextField(
            value = input, onValueChange = { input = it.trim().take(512) },
            label = { Text(stringResource(R.string.ts_code)) }, modifier = Modifier.fillMaxWidth()
        )
        Button(enabled = input.isNotEmpty(), onClick = { review(input) }) { Text(stringResource(R.string.ts_review)) }
    }
    if (state.route != "lan") ShareFold(stringResource(R.string.ts_by_pin), Icons.Default.Devices) {
        var choose by remember { mutableStateOf(false) }
        val candidates = known.keys.filterNot { it == state.self || it in state.pins }.sortedBy { known[it] }
        var id by remember { mutableStateOf("") }
        var fingerprint by remember(id) { mutableStateOf("") }
        Box {
            OutlinedButton(enabled = candidates.isNotEmpty(), onClick = { choose = true }) {
                Text(known[id] ?: stringResource(if (candidates.isEmpty()) R.string.ts_no_peers else R.string.ts_choose))
            }
            DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                candidates.forEach { key ->
                    DropdownMenuItem(text = { Text("${known[key]} · $key") }, onClick = {
                        id = key
                        choose = false
                    })
                }
            }
        }
        if (id in candidates) {
            OutlinedTextField(value = fingerprint, onValueChange = { fingerprint = it.trim().lowercase().take(128) },
                modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ts_fp)) })
            Button(enabled = enabled && fingerprint.length == 64, onClick = {
                review(SharePair(id, fingerprint).code())
            }) { Text(stringResource(R.string.ts_review)) }
        }
    }
    if (state.route != "lan") ShareFold(stringResource(R.string.ts_own), Icons.Default.Fingerprint) {
        SelectionContainer { Text(state.fingerprint, style = MaterialTheme.typography.bodySmall) }
        CopyValue(state.fingerprint)
    }
    if (state.route != "tailscale") ShareFold(stringResource(R.string.ts_lan), Icons.Default.Wifi, state.lanIP) {
        Text(stringResource(R.string.ts_lan_help), style = MaterialTheme.typography.bodyMedium)
        if (guarded) Text(stringResource(R.string.ts_guard))
        if (state.lanError == "lan_discovery_unavailable") Text(stringResource(R.string.ts_discovery_off))
        else if (state.lanError.isNotEmpty()) Text(stringResource(R.string.ts_failed, state.lanError))
        if (lan) {
            OutlinedButton(onClick = { change("") }, enabled = enabled) { Text(stringResource(R.string.ts_lan_off)) }
        }
        if (!guarded && addresses.size > 1) {
            Box {
                OutlinedButton(onClick = { expanded = true }, enabled = enabled && addresses.isNotEmpty()) {
                    Text(stringResource(if (addresses.isEmpty()) R.string.ts_no_lan else R.string.ts_local_addr))
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    for (ip in addresses) DropdownMenuItem(text = { Text(ip) }, onClick = {
                        expanded = false
                        change(ip)
                    })
                }
            }
        }
        if (lan) {
            SelectionContainer { Text(state.lanFingerprint) }
            OutlinedButton(onClick = { show = SharePair("lan:" + state.lanIP, state.lanFingerprint).code() }) {
                Text(stringResource(R.string.ts_lan_qr))
            }
            OutlinedButton(enabled = enabled && !searching, onClick = refresh) {
                Text(stringResource(R.string.ts_find))
            }
            OutlinedTextField(value = manual, onValueChange = { manual = it.trim() }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ts_lan_manual)) })
            if (manual.isNotEmpty() && SharePair.privateIP(manual) && manual != state.lanIP) {
                var pin by remember(manual) { mutableStateOf("") }
                OutlinedTextField(value = pin, onValueChange = { pin = it.trim().lowercase() },
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ts_fp)) })
                Button(onClick = { review(SharePair("lan:$manual", pin).code()) }) {
                    Text(stringResource(R.string.ts_review))
                }
            }
        }
    }
    if (problem != 0) Text(stringResource(problem))
    candidate?.let { pair ->
        val existing = state.pins[pair.id]
        AppAlertDialog(
            onDismissRequest = { candidate = null },
            title = { Text(stringResource(R.string.ts_review)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pair.id)
                    SelectionContainer { Text(pair.fingerprint) }
                    Text(stringResource(when {
                        existing == pair.fingerprint -> R.string.ts_trusted
                        existing != null -> R.string.ts_changed
                        else -> R.string.ts_verify
                    }))
                }
            },
            dismissButton = { TextButton(onClick = { candidate = null }) { Text(stringResource(R.string.ts_dismiss)) } },
            confirmButton = {
                if (existing == null) Button(enabled = enabled, onClick = {
                    candidate = null
                    trust(pair)
                }) { Text(stringResource(R.string.ts_pin)) }
            }
        )
    }
}
