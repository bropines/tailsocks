package io.github.bropines.tailscaled.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import java.io.File

private const val SAVE = "tailshare_offer_save"
private const val WEB = "tailshare_open_web"
private const val COPY = "tailshare_copy_text"
private const val APPS = "tailshare_open_apps"
private const val PREVIEW = "tailshare_preview_image"

internal fun shareActions(context: Context, clipboard: Boolean) = ShareActions(
    save = GlobalSettings.getBoolean(context, SAVE, false),
    web = GlobalSettings.getBoolean(context, WEB, true),
    copy = clipboard && GlobalSettings.getBoolean(context, COPY, true),
    apps = GlobalSettings.getBoolean(context, APPS, false),
    preview = GlobalSettings.getBoolean(context, PREVIEW, false)
)

@Composable
internal fun ShareActionSettings(actions: ShareActions, update: (ShareActions) -> Unit) {
    val context = LocalContext.current
    ShareFold(stringResource(R.string.ts_after), Icons.Default.Settings) {
        ActionSwitch(R.string.ts_auto_web, actions.web) {
            GlobalSettings.setBoolean(context, WEB, it)
            update(actions.copy(web = it))
        }
        if (Feature.CLIPBOARD_ACTIONS.offered()) ActionSwitch(R.string.ts_auto_copy, actions.copy) {
            GlobalSettings.setBoolean(context, COPY, it)
            update(actions.copy(copy = it))
        }
        ActionSwitch(R.string.ts_auto_preview, actions.preview) {
            GlobalSettings.setBoolean(context, PREVIEW, it)
            update(actions.copy(preview = it))
        }
        ActionSwitch(R.string.ts_auto_apps, actions.apps) {
            GlobalSettings.setBoolean(context, APPS, it)
            update(actions.copy(apps = it))
        }
        ActionSwitch(R.string.ts_ask_save, actions.save) {
            GlobalSettings.setBoolean(context, SAVE, it)
            update(actions.copy(save = it))
        }
        Text(stringResource(R.string.ts_auto_hint), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)

    }
}

@Composable
private fun ActionSwitch(label: Int, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = null)
    }
}

// Resolve a neutral web URL first. Sending the real URL as an implicit intent
// could route it to a verified app instead of the user's default browser.
@Suppress("DEPRECATION")
internal fun receivedLinkIntent(context: Context, event: ShareEvent, browser: Boolean): Intent? {
    val scheme = ShareLink.scheme(event.url) ?: return null
    val uri = Uri.parse(event.url).normalizeScheme()
    if (uri.host.isNullOrBlank()) return null
    val view = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
    val file = File(ShareFiles.store(event.dir, event.self), "viewer-$scheme")
    val preferred = if (file.isFile) file.readText() else ""
    if (preferred.isNotEmpty()) return view.setPackage(preferred)
    if (!browser) return view
    val pm = context.packageManager
    val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/")).addCategory(Intent.CATEGORY_BROWSABLE)
    val resolved = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY) ?: return null
    val pkg = resolved.activityInfo?.packageName ?: return null
    if (pkg == context.packageName || pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
            .none { it.activityInfo?.packageName == pkg }) return null
    return view.setPackage(pkg)
}
