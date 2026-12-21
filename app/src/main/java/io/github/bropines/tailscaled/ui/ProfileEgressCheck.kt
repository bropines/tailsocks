package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.ProfileEgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun ProfileEgressCheck(accountId: String) {
    val context = LocalContext.current.applicationContext
    var running by remember(accountId) { mutableStateOf(false) }
    var result by remember(accountId) { mutableStateOf<ProfileEgress.Result?>(null) }
    LaunchedEffect(accountId, running) {
        if (running) {
            result = withContext(Dispatchers.IO) { ProfileEgress.check(context, accountId) }
            running = false
        } else if (result != null) {
            // A one-shot check is not a permanent indication of connection health.
            delay(15_000)
            result = null
        }
    }

    val message = when (result) {
        ProfileEgress.Result.UNAVAILABLE -> R.string.profile_check_unavailable
        ProfileEgress.Result.ADOPTED -> R.string.profile_check_root
        ProfileEgress.Result.CHANGED -> R.string.profile_check_changed
        ProfileEgress.Result.REACHED -> R.string.profile_check_ok
        ProfileEgress.Result.SOCKS_FAILED -> R.string.profile_check_socks_failed
        ProfileEgress.Result.TLS_FAILED -> R.string.profile_check_failed
        null -> if (running) R.string.profile_check_running else R.string.profile_check_hint
    }
    val failed = result == ProfileEgress.Result.SOCKS_FAILED || result == ProfileEgress.Result.TLS_FAILED
    val reached = result == ProfileEgress.Result.REACHED
    val colors = MaterialTheme.colorScheme
    val accent = if (failed) colors.error else colors.primary
    Surface(
        modifier = Modifier.padding(vertical = 4.dp).settingAnchor(stringResource(R.string.profile_check_title)),
        shape = MaterialTheme.shapes.medium,
        color = colors.surfaceVariant.copy(alpha = 0.3f),
        enabled = !running,
        onClick = {
            result = null
            running = true
        },
    ) {
        // ListItem changes its vertical padding based on the number of text
        // baselines, even with minLines. Keep both icons and the rows below still.
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            val icon = when {
                reached -> Icons.Default.CheckCircle
                failed -> Icons.Default.ErrorOutline
                else -> Icons.Default.NetworkCheck
            }
            Icon(icon, null, tint = accent)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.profile_check_title), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(message),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failed || reached) accent else colors.onSurfaceVariant,
                    minLines = 2,
                )
            }
            if (running) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            else Icon(Icons.Default.Refresh, null, tint = colors.onSurfaceVariant)
        }
    }
}
