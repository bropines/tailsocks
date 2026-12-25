package io.github.bropines.tailscaled.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.wrapContextWithLocale
import io.github.bropines.tailscaled.ui.theme.TailSocksTheme
import kotlinx.coroutines.launch

/**
 * The proxy-info widget's configuration (`android:configure`, optional and reconfigurable):
 * which SOCKS5 address mode this instance displays (Local, Wi-Fi/LAN, or Tailnet) and whether
 * it shows a compact power toggle. Saved in the instance's own Glance state.
 */
class ProxyWidgetConfigActivity : ComponentActivity() {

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
        if (provider != ComponentName(this, ProxyInfoWidgetReceiver::class.java)) {
            finish()
            return
        }

        setContent {
            TailSocksTheme {
                ProxyWidgetConfigScreen(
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
private fun ProxyWidgetConfigScreen(
    appWidgetId: Int,
    onSaved: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(ProxyWidgetMode.LOCAL) }
    var showToggle by remember { mutableStateOf(false) }

    LaunchedEffect(appWidgetId) {
        val config = WidgetUpdates.loadProxyConfig(context, appWidgetId)
        mode = config.mode
        showToggle = config.showToggle
        loaded = true
    }

    fun save() = scope.launch {
        WidgetUpdates.saveProxyConfig(context, appWidgetId, ProxyWidgetConfig(mode, showToggle))
        onSaved()
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.widget_proxy_config_title),
                onBack = onCancel,
                actions = {
                    TextButton(
                        onClick = { save() },
                        enabled = loaded,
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
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item { HelpText(stringResource(R.string.widget_proxy_config_help)) }
            item {
                Text(
                    stringResource(R.string.widget_proxy_config_mode_section),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            item {
                ModeRow(
                    title = stringResource(R.string.widget_proxy_mode_local),
                    desc = stringResource(R.string.widget_proxy_mode_local_desc),
                    selected = mode == ProxyWidgetMode.LOCAL,
                    onClick = { mode = ProxyWidgetMode.LOCAL }
                )
            }
            item {
                ModeRow(
                    title = stringResource(R.string.widget_proxy_mode_lan),
                    desc = stringResource(R.string.widget_proxy_mode_lan_desc),
                    selected = mode == ProxyWidgetMode.LAN,
                    onClick = { mode = ProxyWidgetMode.LAN }
                )
            }
            item {
                ModeRow(
                    title = stringResource(R.string.widget_proxy_mode_tailnet),
                    desc = stringResource(R.string.widget_proxy_mode_tailnet_desc),
                    selected = mode == ProxyWidgetMode.TAILNET,
                    onClick = { mode = ProxyWidgetMode.TAILNET }
                )
            }
            item {
                Text(
                    stringResource(R.string.widget_proxy_config_options_section),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            item {
                Surface(
                    onClick = { showToggle = !showToggle },
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    ListItem(
                        leadingContent = {
                            Icon(
                                Icons.Default.PowerSettingsNew,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        supportingContent = {
                            HelpText(
                                stringResource(R.string.widget_proxy_config_show_toggle_desc),
                                inClickableRow = true
                            )
                        },
                        trailingContent = {
                            Switch(checked = showToggle, onCheckedChange = { showToggle = it })
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    ) { Text(stringResource(R.string.widget_proxy_config_show_toggle)) }
                }
            }
        }
    }
}

@Composable
private fun ModeRow(
    title: String,
    desc: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        ListItem(
            leadingContent = { RadioButton(selected = selected, onClick = onClick) },
            supportingContent = { Text(desc, style = MaterialTheme.typography.bodySmall) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
        ) { Text(title) }
    }
}
