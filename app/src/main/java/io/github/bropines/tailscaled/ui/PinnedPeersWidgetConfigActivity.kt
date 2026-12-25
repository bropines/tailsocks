package io.github.bropines.tailscaled.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.wrapContextWithLocale
import io.github.bropines.tailscaled.ui.theme.TailSocksTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The pinned-peers widget's configuration (`android:configure`, optional and reconfigurable):
 * which peers this instance displays and in what order. Saved in the instance's Glance state.
 */
class PinnedPeersWidgetConfigActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapContextWithLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        setResult(RESULT_CANCELED, result)

        val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)?.provider
        if (provider != ComponentName(this, PinnedPeersWidgetReceiver::class.java)) {
            finish()
            return
        }

        setContent {
            TailSocksTheme {
                PinnedPeersWidgetConfigScreen(
                    appWidgetId = appWidgetId,
                    onSaved = {
                        setResult(RESULT_OK, result)
                        finish()
                    },
                    onCancel = { finish() }
                )
            }
        }
    }
}

@Composable
private fun PinnedPeersWidgetConfigScreen(
    appWidgetId: Int,
    onSaved: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var candidates by remember { mutableStateOf<List<PinnedPeerRow>?>(null) }
    var pinnedIds by remember { mutableStateOf(emptyList<String>()) }

    LaunchedEffect(appWidgetId) {
        pinnedIds = WidgetUpdates.loadPinnedPeersConfig(context, appWidgetId).pinnedIds
        candidates = withContext(Dispatchers.IO) { WidgetUpdates.peerChoices(context) }
    }

    fun save() = scope.launch {
        WidgetUpdates.savePinnedPeersConfig(context, appWidgetId, PinnedPeersWidgetConfig(pinnedIds))
        onSaved()
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.widget_pinned_config_title),
                onBack = onCancel,
                actions = {
                    TextButton(
                        onClick = { save() },
                        enabled = candidates != null,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.action_save), fontWeight = FontWeight.Bold)
                    }
                }
            )
        }
    ) { padding ->
        val loaded = candidates
        if (loaded == null) {
            Column(Modifier.fillMaxSize().padding(padding).padding(24.dp)) { CircularProgressIndicator() }
            return@Scaffold
        }
        val byId = loaded.associateBy { it.id }
        val chosen = pinnedIds.distinct().map { id ->
            byId[id] ?: PinnedPeerRow(id = id, name = "", ip = "", online = false)
        }
        val others = loaded.filter { it.id !in pinnedIds }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item { HelpText(stringResource(R.string.widget_pinned_config_help)) }
            if (chosen.isNotEmpty()) {
                item {
                    Text(
                        stringResource(R.string.widget_pinned_config_selected),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                itemsIndexed(chosen, key = { _, p -> "pin-${p.id}" }) { index, peer ->
                    PeerConfigRow(peer, checked = true, onToggle = { pinnedIds = pinnedIds - peer.id }) {
                        IconButton(onClick = { pinnedIds = moved(pinnedIds, index, -1) }, enabled = index > 0) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.widget_config_move_up))
                        }
                        IconButton(onClick = { pinnedIds = moved(pinnedIds, index, 1) }, enabled = index < chosen.lastIndex) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.widget_config_move_down))
                        }
                    }
                }
            }
            if (others.isNotEmpty()) {
                item {
                    Text(
                        stringResource(if (chosen.isEmpty()) R.string.widget_pinned_config_all else R.string.widget_pinned_config_others),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                items(others, key = { "peer-${it.id}" }) { peer ->
                    PeerConfigRow(peer, checked = false, onToggle = { pinnedIds = pinnedIds + peer.id })
                }
            }
            if (loaded.isEmpty() && chosen.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.widget_pinned_peers_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun PeerConfigRow(
    peer: PinnedPeerRow,
    checked: Boolean,
    onToggle: () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    val supporting = when {
        peer.name.isEmpty() -> stringResource(R.string.widget_config_gone)
        !peer.online -> "${peer.ip} · ${stringResource(R.string.widget_offline)}"
        else -> peer.ip
    }
    Surface(
        onClick = onToggle,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        ListItem(
            leadingContent = { Checkbox(checked = checked, onCheckedChange = { onToggle() }) },
            supportingContent = { Text(supporting, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingContent = { Row { trailing() } },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
        ) { Text(peer.name.ifEmpty { peer.id }, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}
