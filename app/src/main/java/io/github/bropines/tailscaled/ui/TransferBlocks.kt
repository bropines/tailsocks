package io.github.bropines.tailscaled.ui

import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import java.util.Date

internal const val OPEN_DROP_INBOX = "open_drop_inbox"

internal fun transferIntent(context: Context, share: Boolean, send: Boolean): Intent =
    if (share) Intent(context, TailShareActivity::class.java).putExtra(SHARE_INBOX, !send)
    else Intent(context, FilesActivity::class.java)
        .putExtra(FilesActivity.EXTRA_OPEN_TAILDROP, true)
        .putExtra(FilesActivity.EXTRA_SEND_TAILDROP, send)
        .putExtra(OPEN_DROP_INBOX, !send)

internal data class Arrivals(val receipts: Receipts = Receipts(), val pending: Int = 0) {
    val shareCount get() = pending + receipts.share
    val total get() = receipts.drop + shareCount
}

@Composable
internal fun rememberArrivals(profile: String, preview: Boolean): Arrivals {
    if (preview) return Arrivals()
    val context = LocalContext.current
    val revision by TransferFeed.revision.collectAsState()
    return remember(context, profile, revision) {
        Arrivals(TransferFeed.read(context, profile), TransferFeed.pending(context, profile))
    }
}

@Composable
internal fun MarkReceiptsSeen(profile: String, share: Boolean) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    LaunchedEffect(owner, profile, share) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            TransferFeed.revision.collect { TransferFeed.seen(context, profile, share) }
        }
    }
}

internal fun Arrival.description(context: Context): String {
    val type = when (kind) {
        "batch" -> context.getString(R.string.ts_count, count)
        "text" -> context.getString(R.string.ts_text)
        "link" -> context.getString(R.string.ts_url)
        "image" -> context.getString(R.string.ts_image)
        else -> context.getString(R.string.ts_file)
    }
    return if (size > 0 && kind != "text" && kind != "link")
        type + " · " + Formatter.formatShortFileSize(context, size) else type
}

@Composable
internal fun TransferNotice(data: Arrivals, open: (Boolean) -> Unit) {
    if (data.total == 0) return
    Surface(Modifier.fillMaxWidth().padding(bottom = 10.dp), shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer) {
        Column {
            for (share in listOf(true, false)) {
                val count = if (share) data.receipts.share else data.receipts.drop
                val lines = listOfNotNull(
                    if (share && data.pending > 0) stringResource(R.string.transfer_pending, data.pending) else null,
                    if (count > 0) stringResource(R.string.transfer_new, count) else null)
                if (lines.isEmpty()) continue
                Row(Modifier.fillMaxWidth().clickable { open(share) }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.Inbox, null)
                    Text(if (share) "TailShare" else "Taildrop", style = MaterialTheme.typography.titleSmall)
                    Text(lines.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
internal fun TransferBlock(modifier: Modifier, data: Arrivals, send: Boolean, open: (Boolean, Boolean) -> Unit) {
    val context = LocalContext.current
    Surface(modifier, shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(if (send) Icons.AutoMirrored.Filled.Send else Icons.Default.Inbox, null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(if (send) R.string.transfer_send else R.string.transfer_history),
                    style = MaterialTheme.typography.titleMedium)
            }
            if (!send) {
                if (data.receipts.rows.isEmpty()) Text(stringResource(R.string.transfer_empty),
                    style = MaterialTheme.typography.bodySmall)
                data.receipts.rows.take(4).forEach { row ->
                    Row(Modifier.fillMaxWidth().clickable { open(row.share, false) }.heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (row.share) "TailShare" else "Taildrop", style = MaterialTheme.typography.labelLarge)
                            Text(row.description(context), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(DateFormat.format("dd.MM  HH:mm", Date(row.at)).toString(), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (share in listOf(false, true)) {
                    FilledTonalButton({ open(share, send) }, Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) {
                        Text(if (share) "TailShare" else "Taildrop")
                    }
                }
            }
        }
    }
}
