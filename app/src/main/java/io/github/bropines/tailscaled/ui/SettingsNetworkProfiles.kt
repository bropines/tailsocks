package io.github.bropines.tailscaled.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.UUID

private const val MAX_PROFILES = 32
private const val MAX_EXITS = 16

private fun <T> List<T>.raise(index: Int): List<T> = toMutableList().apply {
    add(index - 1, removeAt(index))
}

@Composable
internal fun NetworkProfilesCard(env: SettingsPageEnv) {
    val context = env.context
    val account = env.activeAccount.id
    val revision by NetworkProfileStore.changes.collectAsState()
    val profiles = remember(account, revision) { NetworkProfileStore.read(context, account) }
    var editing by remember(account) { mutableStateOf<NetworkProfile?>(null) }
    var deleting by remember(account) { mutableStateOf<NetworkProfile?>(null) }
    var journal by remember(account) { mutableStateOf(false) }

    // A manual exit choice in another surface can turn automation off while the editor is open.
    fun update(transform: (NetworkProfiles) -> NetworkProfiles) {
        NetworkProfileStore.update(context, account, transform)
    }

    SettingsCard(stringResource(R.string.np_title)) {
        SettingsSwitchItem(
            stringResource(R.string.np_enable),
            stringResource(if (profiles.entries.isEmpty()) R.string.np_start else R.string.np_desc),
            Icons.AutoMirrored.Filled.AltRoute, profiles.enabled, enabled = profiles.enabled || profiles.entries.isNotEmpty(),
        ) { enabled -> update { it.copy(enabled = enabled && it.entries.isNotEmpty()) } }
        if (profiles.entries.isNotEmpty()) {
            Text(
                stringResource(R.string.np_direct_warning), Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface,
            )
            HelpText(stringResource(R.string.np_matching), Modifier.padding(vertical = 8.dp), lines = 4)
            profiles.entries.forEachIndexed { index, profile ->
                val pinned = profiles.pinned == profile.id
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (pinned) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable { editing = profile }.padding(12.dp)) {
                            Text(profile.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (pinned) stringResource(R.string.np_pinned)
                                else if (profile.ssid.isEmpty()) stringResource(profile.transport.label()) else profile.ssid,
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (index > 0) RaiseButton(profile.name) {
                            update {
                                if (it.entries == profiles.entries) it.copy(entries = it.entries.raise(index)) else it
                            }
                        }
                        IconButton(onClick = {
                            update { current ->
                                if (current.entries.none { it.id == profile.id } || current.pinned != profiles.pinned) current
                                else current.copy(pinned = if (pinned) null else profile.id)
                            }
                        }) {
                            Icon(
                                if (pinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                                stringResource(if (pinned) R.string.np_unpin else R.string.np_pin, profile.name),
                            )
                        }
                        IconButton(onClick = { editing = profile }) {
                            Icon(Icons.Default.Edit, stringResource(R.string.np_edit, profile.name))
                        }
                    }
                }
            }
        }
        OutlinedButton(
            onClick = { editing = NetworkProfile(id = UUID.randomUUID().toString()) },
            enabled = profiles.entries.size < MAX_PROFILES,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        ) {
            Icon(Icons.Default.Add, null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.np_new))
        }
        ProfileEgressCheck(account)
        SettingsClickableItem(
            stringResource(R.string.np_journal), stringResource(R.string.np_journal_desc), Icons.Default.History
        ) { journal = true }
    }

    if (editing == null && !journal) return
    // Widget caches are per-account and may be empty when no widget is installed.
    val nodes by produceState(ExitNodeCache.read(env.profilePrefs), account) {
        val live = withContext(Dispatchers.IO) {
            if (AccountManager.getActiveAccount(context).id != account) return@withContext null
            val status = DaemonStatus.readOrNull() ?: return@withContext null
            if (AccountManager.getActiveAccount(context).id != account || status.peers == null) return@withContext null
            liveExitNodes(status).sortedBy { it.name.lowercase() }
        }
        if (live != null) value = live
    }
    val byId = remember(nodes) { nodes.associateBy { it.id } }
    if (journal) {
        val events = remember(account, revision) { NetworkProfileStore.journal(context, account) }
        ProfileJournal(events, profiles, byId, { journal = false }) {
            NetworkProfileStore.clearJournal(context, account)
        }
    }
    editing?.let { profile ->
        // A new draft is the only one that starts with an empty name.
        val existing = profile.name.isNotEmpty()
        ProfileEditor(profile, byId, existing, { editing = null }, { deleting = profile }) { saved ->
            update { current ->
                when {
                    existing -> current.copy(entries = current.entries.map { if (it == profile) saved else it })
                    current.entries.size >= MAX_PROFILES || current.entries.any { it.id == saved.id } -> current
                    else -> current.copy(entries = current.entries + saved)
                }
            }
            editing = null
        }
    }
    deleting?.let { target ->
        AppAlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.np_delete, target.name)) },
            confirmButton = {
                TextButton(onClick = {
                    update { it.without(target.id) }
                    deleting = null
                    editing = null
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

private fun ProfileTransport.label() = when (this) {
    ProfileTransport.ANY -> R.string.np_any
    ProfileTransport.WIFI -> R.string.np_wifi
    ProfileTransport.MOBILE -> R.string.np_mobile
    ProfileTransport.ETHERNET -> R.string.np_ethernet
}

@Composable
private fun RaiseButton(name: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(Icons.Default.ArrowUpward, stringResource(R.string.np_raise, name))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileEditor(
    initial: NetworkProfile,
    available: Map<String, ExitNodeOption>,
    existing: Boolean,
    close: () -> Unit,
    delete: () -> Unit,
    save: (NetworkProfile) -> Unit,
) {
    var draft by remember(initial) { mutableStateOf(initial) }
    AppModalSheet(onDismissRequest = close) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(if (existing) R.string.np_change else R.string.np_new),
                Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (existing) IconButton(onClick = delete) {
                Icon(Icons.Default.Delete, stringResource(R.string.action_delete), tint = MaterialTheme.colorScheme.error)
            }
        }
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CompactTextField(draft.name, { if (it.length <= 64) draft = draft.copy(name = it) },
                label = stringResource(R.string.np_name))
            Text(stringResource(R.string.np_network), style = MaterialTheme.typography.titleSmall)
            val icons = listOf(Icons.Default.Public, Icons.Default.Wifi, Icons.Default.SignalCellularAlt, Icons.Default.Lan)
            ProfileTransport.entries.chunked(2).forEach { pair ->
                ModeTileRow {
                    pair.forEach { type ->
                        ModeTile(
                            stringResource(type.label()), icons[type.ordinal], draft.transport == type,
                            nested = true, modifier = Modifier.weight(1f)
                        ) { draft = draft.copy(transport = type) }
                    }
                }
            }
            if (draft.transport == ProfileTransport.WIFI) WifiNameField(draft.ssid) { draft = draft.copy(ssid = it) }
            Text(stringResource(R.string.np_exits), style = MaterialTheme.typography.titleSmall)
            HelpText(stringResource(R.string.np_priority), lines = 3)
            if (available.isEmpty()) Text(stringResource(R.string.np_empty), style = MaterialTheme.typography.bodySmall)
            Column {
                for (id in (draft.exits + available.keys).distinct()) {
                    val node = available[id]
                    val index = draft.exits.indexOf(id)
                    val selected = index >= 0
                    val name = node?.name?.ifBlank { node.ip } ?: id
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.weight(1f).toggleable(
                                value = selected,
                                enabled = selected || draft.exits.size < MAX_EXITS,
                                role = Role.Checkbox,
                            ) { checked ->
                                draft = draft.copy(exits = if (checked) draft.exits + id else draft.exits - id)
                            }.heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = selected, onCheckedChange = null, enabled = selected || draft.exits.size < MAX_EXITS)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(if (selected) stringResource(R.string.np_rank, index + 1, name) else name,
                                    style = MaterialTheme.typography.bodyMedium)
                                Text(node?.ip ?: stringResource(R.string.np_unavailable),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (index > 0) RaiseButton(name) { draft = draft.copy(exits = draft.exits.raise(index)) }
                    }
                }
            }
            if (draft.exits.size > 1) {
                Row(
                    Modifier.fillMaxWidth().toggleable(draft.autoReturn, role = Role.Switch) {
                        draft = draft.copy(autoReturn = it)
                    }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.np_auto_return), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = draft.autoReturn, onCheckedChange = null)
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) }
            Spacer(Modifier.width(8.dp))
            Button(
                enabled = draft.name.isNotBlank() && draft.exits.isNotEmpty(),
                onClick = {
                    save(draft.copy(name = draft.name.trim(), ssid = if (draft.transport == ProfileTransport.WIFI) draft.ssid else ""))
                },
            ) { Text(stringResource(R.string.action_save)) }
        }
    }
}

@Composable
private fun WifiNameField(value: String, onChange: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var unavailable by remember { mutableStateOf(false) }
    var precise by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
    }
    fun useCurrent() {
        scope.launch {
            val ssid = withContext(Dispatchers.IO) { ProfileNetwork.current(context, readSsid = true)?.ssid }
            unavailable = ssid.isNullOrEmpty()
            if (!ssid.isNullOrEmpty()) onChange(ssid)
        }
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        precise = it[Manifest.permission.ACCESS_FINE_LOCATION] == true
        unavailable = !precise
        // Granting access for a manually entered SSID must not replace it.
        if (precise && value.isEmpty()) useCurrent()
    }
    CompactTextField(value, { if (it.toByteArray().size <= 32) onChange(it) }, label = stringResource(R.string.np_ssid))
    Text(stringResource(R.string.np_wifi_hint), style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            if (precise || value.isEmpty()) useCurrent()
            precise = true
        } else {
            request.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        }
    }) { Text(stringResource(if (value.isNotEmpty() && !precise) R.string.np_grant else R.string.np_use_wifi)) }
    if (unavailable) Text(stringResource(R.string.np_wifi_unavailable),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileJournal(
    events: List<ProfileEvent>,
    profiles: NetworkProfiles,
    nodes: Map<String, ExitNodeOption>,
    close: () -> Unit,
    clear: () -> Unit,
) {
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM) }
    var confirming by remember { mutableStateOf(false) }
    AppModalSheet(onDismissRequest = close) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.np_journal), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = { confirming = true }, enabled = events.isNotEmpty()) {
                Icon(Icons.Default.Delete, stringResource(R.string.action_clear))
            }
            IconButton(onClick = close) { Icon(Icons.Default.Close, stringResource(R.string.action_close)) }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(20.dp)) {
            if (events.isEmpty()) item { Text(stringResource(R.string.np_journal_empty)) }
            items(events) { event ->
                val reason = when (event.reason) {
                    ProfileEventReason.MATCH -> R.string.np_event_match
                    ProfileEventReason.NO_MATCH -> R.string.np_event_no_match
                    ProfileEventReason.SELECT -> R.string.np_event_select
                    ProfileEventReason.FAILOVER -> R.string.np_event_failover
                    ProfileEventReason.RETURN -> R.string.np_event_return
                    ProfileEventReason.NO_CANDIDATE -> if (event.exitId.isEmpty()) R.string.np_event_none else R.string.np_event_probe
                    ProfileEventReason.MANUAL -> R.string.np_event_manual
                    ProfileEventReason.REFUSED -> R.string.np_event_refused
                    ProfileEventReason.DISABLED -> R.string.np_event_disabled
                    ProfileEventReason.SSID_UNAVAILABLE -> R.string.np_event_wifi
                }
                val detail = listOfNotNull(
                    profiles.entries.firstOrNull { it.id == event.profileId }?.name,
                    nodes[event.exitId]?.name?.takeIf { it.isNotBlank() } ?: event.exitId.takeIf { it.isNotEmpty() }
                ).joinToString(" · ")
                Column(Modifier.padding(vertical = 10.dp)) {
                    Text(date.format(Date(event.timeMs)), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                    Text(stringResource(reason), style = MaterialTheme.typography.bodyMedium)
                    if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
        }
    }
    if (confirming) AppAlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text(stringResource(R.string.np_journal_clear)) },
        confirmButton = {
            TextButton(onClick = { clear(); confirming = false }) { Text(stringResource(R.string.action_clear)) }
        },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.action_cancel)) } },
    )
}
