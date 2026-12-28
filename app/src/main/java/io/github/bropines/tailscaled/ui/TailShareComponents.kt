package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import io.github.bropines.tailscaled.models.PeerData

internal const val SHARE_PAIR_CODE = "tailshare_pair_code"
internal const val SHARE_INBOX = "tailshare_inbox"
internal const val FILES_START = "files_start_page"

internal enum class SharePage { SEND, INBOX, HISTORY, SETTINGS, PAIR }

@Composable
internal fun ShareRow(
    title: String, icon: ImageVector, detail: String? = null, device: PeerData? = null,
    enabled: Boolean = true, checked: Boolean? = null, expanded: Boolean? = null,
    click: () -> Unit
) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = click)
        .heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (device != null) PeerOsIcon(device, 38.dp, 22.dp, MaterialTheme.colorScheme.primary)
        else Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.size(38.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        when {
            checked != null -> RadioButton(selected = checked, onClick = null, enabled = enabled)
            expanded != null -> Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            else -> Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ShareFold(title: String, icon: ImageVector, detail: String? = null,
                       content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TaildropGroup {
        ShareRow(title, icon, detail, expanded = open) { open = !open }
        if (open) Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun FileStartChoice() {
    val context = LocalContext.current
    val choices = listOf("TailDrive", "Taildrop", "TailShare")
    var current by remember { mutableStateOf(GlobalSettings.getString(context, FILES_START, choices.first())) }
    ShareFold(stringResource(R.string.ts_start_files), Icons.Default.Folder, current) {
        choices.forEach { name ->
            ShareRow(name, when (name) {
                "TailDrive" -> Icons.Default.Storage
                "Taildrop" -> Icons.Default.FileDownload
                else -> Icons.Default.Share
            }, checked = name == current) {
                GlobalSettings.setString(context, FILES_START, name)
                current = name
            }
        }
    }
}

@Composable
internal fun ShareEmpty(icon: ImageVector, title: String, hint: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Icon(icon, null, Modifier.padding(18.dp).size(36.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center)
    }
}

@Composable
internal fun ShareRecipients(
    devices: Map<String, PeerData>, pins: Set<String>, selected: String,
    enabled: Boolean, choose: (String) -> Unit, pair: (() -> Unit)?
) {
    val ids = remember(devices, pins) { pins.sortedBy { devices[it]?.getDisplayName() ?: it } }
    var all by rememberSaveable { mutableStateOf(false) }
    var changing by rememberSaveable(selected) { mutableStateOf(false) }
    val collapsed = selected in ids && !changing
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        TaildropSectionHeading(stringResource(R.string.ts_to), if (collapsed) null else ids.size)
        if (pair != null && ids.isNotEmpty()) {
            FilledTonalIconButton(onClick = pair, enabled = enabled, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Add, stringResource(R.string.ts_add_device), Modifier.size(20.dp))
            }
        }
    }
    TaildropGroup {
        if (ids.isEmpty() && pair != null) {
            ShareRow(stringResource(R.string.ts_add_device), Icons.Default.Add, stringResource(R.string.ts_pair_hint), click = pair)
        } else {
            val shown = if (collapsed) listOf(selected) else if (all) ids else ids.take(4)
            shown.forEachIndexed { index, id ->
                if (index != 0) TaildropRowDivider()
                ShareRow(devices[id]?.getDisplayName() ?: id, Icons.Default.Devices,
                    if (collapsed) stringResource(R.string.ts_change_device) else if (id.startsWith("lan:")) "LAN" else id,
                    devices[id], enabled) {
                    if (collapsed) changing = true else { choose(id); changing = false }
                }
            }
            if (!collapsed && ids.size > 4) TaildropMoreRow(if (all) stringResource(R.string.ts_hide)
                else stringResource(R.string.ts_all_devices, ids.size), { all = !all })
        }
    }
}

internal data class ShareTile(val icon: ImageVector, val label: Int, val selected: Boolean = false, val click: () -> Unit)

@Composable
internal fun ShareTiles(tiles: List<ShareTile>, columns: Int = 3) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            tiles.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    group.forEach { tile ->
                        Surface(selected = tile.selected, onClick = tile.click, shape = MaterialTheme.shapes.medium,
                            color = if (tile.selected) colors.primaryContainer else colors.surfaceContainerHigh,
                            contentColor = if (tile.selected) colors.onPrimaryContainer else colors.onSurface,
                            modifier = Modifier.weight(1f).fillMaxHeight()) {
                            Column(Modifier.heightIn(min = 70.dp).padding(horizontal = 4.dp, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                                Icon(tile.icon, null, Modifier.size(22.dp),
                                    tint = if (tile.selected) colors.onPrimaryContainer else colors.primary)
                                Text(stringResource(tile.label), style = MaterialTheme.typography.labelLarge,
                                    textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
        }
    }
}

// The Files pager owns the tab strip. Keep the actions inside TailShare as separate tiles.
@Composable
internal fun SharePageTiles(page: SharePage, offers: Int, select: (SharePage) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    Row(
        Modifier.readableWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .selectableGroup().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        @Composable
        fun Tile(target: SharePage, icon: ImageVector, label: Int) {
            val active = page == target
            val source = remember { MutableInteractionSource() }
            Surface(
                selected = active,
                onClick = { if (!active) select(target) },
                interactionSource = source,
                modifier = Modifier.weight(1f).fillMaxHeight().tvFocusRing(source, shape),
                shape = shape,
                color = if (active) colors.secondaryContainer else colors.surfaceContainer,
                contentColor = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant
            ) {
                Column(
                    Modifier.heightIn(min = 64.dp).padding(horizontal = 4.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(icon, null, Modifier.size(22.dp))
                        if (target == SharePage.INBOX && offers > 0) {
                            Badge(containerColor = colors.primary, contentColor = colors.onPrimary) {
                                Text(if (offers > 99) "99+" else offers.toString())
                            }
                        }
                    }
                    Text(stringResource(label), style = MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.Center)
                }
            }
        }
        Tile(SharePage.SEND, Icons.Default.Upload, R.string.ts_out)
        Tile(SharePage.INBOX, Icons.Default.Inbox, R.string.ts_in)
        Tile(SharePage.HISTORY, Icons.Default.History, R.string.ts_recent)
    }
}

@Composable
internal fun ShareNetwork(mode: ShareRoute, state: ShareReply, enabled: Boolean, change: (ShareRoute) -> Unit) {
    val context = LocalContext.current
    val labels = listOf(stringResource(R.string.ts_auto), "Tailscale", "LAN")
    val guarded = ExitKillSwitch.isOn(context)
    val address = state.lanIP.takeIf { mode != ShareRoute.TAILSCALE && it.isNotBlank() }
    ShareFold(stringResource(R.string.ts_route), when (mode) {
        ShareRoute.AUTO -> Icons.Default.AutoAwesome
        ShareRoute.TAILSCALE -> Icons.Default.Hub
        ShareRoute.LAN -> Icons.Default.Wifi
    }, listOfNotNull(labels[mode.ordinal], address).joinToString(" · ")) {
        val colors = MaterialTheme.colorScheme
        val icons = listOf(Icons.Default.AutoAwesome, Icons.Default.Hub, Icons.Default.Wifi)
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ShareRoute.entries.forEach { option ->
                val selected = option == mode
                val available = enabled && !(guarded && option == ShareRoute.LAN)
                Surface(
                    selected = selected, enabled = available,
                    onClick = { if (!selected) change(option) },
                    shape = MaterialTheme.shapes.large,
                    color = if (selected) colors.primary else colors.surfaceContainerHigh,
                    contentColor = if (selected) colors.onPrimary else colors.onSurface,
                    border = if (selected) null else androidx.compose.foundation.BorderStroke(
                        1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier.weight(1f).fillMaxHeight()
                ) {
                    Box(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Surface(shape = androidx.compose.foundation.shape.CircleShape,
                                color = if (selected) colors.onPrimary.copy(alpha = 0.18f) else colors.secondaryContainer) {
                                Icon(icons[option.ordinal], null, Modifier.padding(7.dp).size(20.dp),
                                    tint = if (selected) colors.onPrimary else colors.onSecondaryContainer)
                            }
                            Text(labels[option.ordinal], style = MaterialTheme.typography.labelMedium,
                                textAlign = TextAlign.Center)
                        }
                        if (selected) Icon(Icons.Default.Check, null,
                            Modifier.align(Alignment.TopEnd).padding(6.dp).size(14.dp))
                    }
                }
            }
        }
        Text(stringResource(when {
            guarded && mode != ShareRoute.TAILSCALE -> R.string.ts_guard
            mode == ShareRoute.AUTO -> R.string.ts_route_auto_hint
            mode == ShareRoute.LAN -> R.string.ts_local_hint
            else -> R.string.ts_tail_hint
        }), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun NearbyDevices(results: List<ShareNeighbor>, busy: Boolean, select: (ShareNeighbor) -> Unit) {
    if (busy && results.isEmpty()) TaildropMutedLine(stringResource(R.string.ts_searching), Icons.Default.Wifi)
    if (results.isEmpty()) return
    TaildropSectionHeading(stringResource(R.string.ts_nearby), results.size)
    TaildropGroup {
        results.forEachIndexed { index, neighbor ->
            if (index > 0) TaildropRowDivider()
            ShareRow(neighbor.name.take(64).ifBlank { "TailShare" }, Icons.Default.Wifi,
                neighbor.id.removePrefix("lan:")) { select(neighbor) }
        }
    }
}

/** One visual language for offers, receipts and the outgoing queue. */
@Composable
internal fun TransferRow(
    title: String, peer: String, device: String?, bytes: Long, icon: ImageVector,
    status: String?, failed: Boolean = false, expanded: Boolean? = null,
    toggle: () -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    val accent = if (failed) colors.error else colors.primary
    val lan = peer.startsWith("lan:")
    val name = device ?: peer.removePrefix("lan:")
    val subtitle = listOfNotNull(name.takeIf { it.isNotBlank() }, bytes.takeIf { it > 0 }?.let {
        android.text.format.Formatter.formatFileSize(LocalContext.current, it)
    }).joinToString(" · ")
    Row(Modifier.fillMaxWidth().then(if (expanded != null)
        Modifier.clickable(role = Role.Button, onClick = toggle) else Modifier)
        .padding(horizontal = 14.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = MaterialTheme.shapes.medium, color = accent.copy(alpha = 0.12f)) {
            Icon(icon, null, Modifier.padding(11.dp).size(22.dp), tint = accent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = if (expanded == false) 1 else 3,
                overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (peer.isNotBlank()) Surface(shape = MaterialTheme.shapes.small, color = colors.surfaceContainerHighest) {
                    Row(Modifier.padding(horizontal = 7.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(if (lan) Icons.Default.Wifi else Icons.Default.Hub, null, Modifier.size(13.dp))
                        Text(if (lan) "LAN" else "Tailscale", style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (status != null) Text(status, style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(vertical = 2.dp), color = accent)
            }
        }
        if (expanded != null) Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            null, tint = colors.onSurfaceVariant)
    }
}
