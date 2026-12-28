package io.github.bropines.tailscaled.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

// All cards showing the same scheme refresh when one of them changes the preference.
private var viewerRevision by mutableIntStateOf(0)
private val viewerLock = Mutex()

private data class Viewer(val label: String, val pkg: String)

@Suppress("DEPRECATION")
private fun viewers(context: Context, intent: Intent): List<Viewer> {
    val pm = context.packageManager
    return pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).mapNotNull { item ->
        val activity = item.activityInfo ?: return@mapNotNull null
        if (!activity.exported || !activity.enabled || activity.packageName == context.packageName) return@mapNotNull null
        Viewer(item.loadLabel(pm).toString().take(80), activity.packageName)
    }.distinctBy { it.pkg }.sortedBy { it.label }
}

// A remembered package is a local choice per scheme and node. It confers no
// permission to launch anything without a fresh, explicit acceptance.
@Composable
internal fun ShareOpenLink(event: ShareEvent) {
    val context = LocalContext.current
    val scheme = remember(event.url) { ShareLink.scheme(event.url) } ?: return
    val view = remember(event.url) {
        Intent(Intent.ACTION_VIEW, Uri.parse(event.url).normalizeScheme()).addCategory(Intent.CATEGORY_BROWSABLE)
    }
    if (view.data?.host.isNullOrBlank()) return
    val file = remember(event.dir, event.self, scheme) {
        File(ShareFiles.store(event.dir, event.self), "viewer-$scheme")
    }
    val scope = rememberCoroutineScope()
    var preferred by remember(file, viewerRevision) { mutableStateOf<String?>(null) }
    var choices by remember { mutableStateOf<List<Viewer>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(file, viewerRevision) {
        preferred = withContext(Dispatchers.IO) { runCatching { if (file.isFile) file.readText() else "" }.getOrNull() }
    }
    Button(enabled = preferred != null && !busy, onClick = {
        val pkg = preferred.orEmpty()
        busy = true
        scope.launch {
            val available = pkg.isEmpty() || withContext(Dispatchers.IO) {
                runCatching { viewers(context, view).any { it.pkg == pkg } }.getOrDefault(false)
            }
            failed = !available || !context.tryStartActivity(Intent(view).apply { if (pkg.isNotEmpty()) setPackage(pkg) })
            busy = false
        }
    }) { Text(stringResource(R.string.ts_open)) }
    if (failed) Text(stringResource(R.string.ts_view_error), color = MaterialTheme.colorScheme.error)
    TextButton(enabled = !busy, onClick = {
        busy = true
        scope.launch {
            choices = withContext(Dispatchers.IO) { runCatching { viewers(context, view) }.getOrDefault(emptyList()) }
            busy = false
        }
    }) {
        Text(stringResource(R.string.ts_view_default, scheme, preferred?.takeIf { it.isNotBlank() } ?: stringResource(R.string.ts_system)))
    }
    choices?.let { apps ->
        DropdownMenu(expanded = true, onDismissRequest = { choices = null }) {
            for (app in listOf(Viewer(stringResource(R.string.ts_system), "")) + apps) {
                DropdownMenuItem(text = { Text(listOf(app.label, app.pkg).filter { it.isNotBlank() }.joinToString("\n")) },
                    onClick = {
                        choices = null
                        busy = true
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                viewerLock.withLock { runCatching { ShareFiles.write(file, app.pkg) }.isSuccess }
                            }
                            if (ok) viewerRevision++
                            failed = !ok
                            busy = false
                        }
                    })
            }
        }
    }
}
