package io.github.bropines.tailscaled.ui

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import appctr.Appctr
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// A transfer can move out of the three most recent cards while the user is
// choosing a destination. Own the result and the copy at activity scope so
// neither recycling a card nor rotating the device can route it to a new file.
internal class ShareExportModel : ViewModel() {
    var pending by mutableStateOf<ShareEvent?>(null)
        private set
    var message by mutableIntStateOf(0)
        private set
    var copying by mutableStateOf(false)
        private set

    fun select(event: ShareEvent, launch: () -> Boolean) {
        if (pending != null) return
        message = 0
        pending = event
        if (!launch()) {
            pending = null
            message = R.string.ts_file_error
        }
    }

    fun save(app: Context, uri: Uri?) {
        val event = pending ?: return
        if (copying) return
        if (uri == null) {
            pending = null
            return
        }
        copying = true
        viewModelScope.launch {
            try {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val active = TailShare.directory(app, AccountManager.activeId(app))
                        val state = AppJson.decodeFromString<ShareReply>(Appctr.shareStateJSON())
                        require(active?.absolutePath == event.dir && state.dir == event.dir && state.self == event.self)
                        ShareFiles.export(app, event, uri)
                    }.isSuccess
                }
                message = if (ok) R.string.ts_saved else R.string.ts_file_error
            } finally {
                pending = null
                copying = false
            }
        }
    }
}

internal class ShareExportAction(val pending: ShareEvent?, val launch: (ShareEvent) -> Unit)

@Composable
internal fun shareExportAction(model: ShareExportModel): ShareExportAction {
    val context = LocalContext.current
    val export = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        model.save(context.applicationContext, if (result.resultCode == Activity.RESULT_OK) result.data?.data else null)
    }
    return ShareExportAction(model.pending) { event ->
        model.select(event) {
            val intent = if (event.type == "batch") ActivityResultContracts.OpenDocumentTree().createIntent(context, null)
            else ActivityResultContracts.CreateDocument(ShareFiles.mime(event.mime)).createIntent(context, ShareFiles.name(event.name))
            export.tryLaunch(intent)
        }
    }
}

private val previewLock = Mutex()

private fun preview(event: ShareEvent): Bitmap? {
    val path = ShareFiles.received(event).path
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, opts)
    val largest = maxOf(opts.outWidth, opts.outHeight)
    if (largest !in 1..32768 || opts.outWidth.toLong() * opts.outHeight > 128_000_000L) return null
    while (largest / opts.inSampleSize.coerceAtLeast(1) > 1024) opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
    opts.inJustDecodeBounds = false
    return BitmapFactory.decodeFile(path, opts)
}

@Composable
internal fun SavedShare(event: ShareEvent, previewPath: MutableState<String?>, export: ShareExportAction, removed: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (message != 0) Text(stringResource(message))
    if (event.type == "image") {
        val expanded = previewPath.value == event.path
        if (expanded) {
            // Leaving this branch releases the only retained bitmap. Serialize decoding
            // because BitmapFactory itself cannot be interrupted by coroutine cancellation.
            var image by remember(event.path) { mutableStateOf<Bitmap?>(null) }
            var loading by remember(event.path) { mutableStateOf(true) }
            LaunchedEffect(event.path) {
                image = withContext(Dispatchers.IO) {
                    previewLock.withLock { runCatching { preview(event) }.getOrNull() }
                }
                loading = false
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            else image?.let { Image(it.asImageBitmap(), event.name, Modifier.fillMaxWidth().heightIn(max = 300.dp)) }
                ?: Text(stringResource(R.string.ts_file_error))
        }
        TextButton(enabled = !busy, onClick = {
            previewPath.value = if (expanded) null else event.path
        }) { Text(stringResource(if (expanded) R.string.ts_hide else R.string.ts_preview)) }
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        if (event.type != "batch") {
            OutlinedButton(enabled = !busy, onClick = {
                busy = true
                message = 0
                scope.launch {
                    val intent = withContext(Dispatchers.IO) {
                        runCatching { TailShareViewer.openIntent(context.applicationContext, event) }.getOrNull()
                    }
                    if (intent == null || !context.tryStartActivity(intent)) message = R.string.ts_file_error
                    busy = false
                }
            }) { Text(stringResource(R.string.ts_open_file)) }
        }
        Button(enabled = !busy && export.pending == null, onClick = { export.launch(event) }) {
            Text(stringResource(R.string.ts_export))
        }
        TextButton(enabled = !busy && export.pending?.path != event.path, onClick = { deleting = true }) {
            Text(stringResource(R.string.ts_remove))
        }
    }
    if (deleting) AppAlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text(stringResource(R.string.ts_delete)) },
        text = { Text(event.name) },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.ts_keep)) } },
        confirmButton = {
            TextButton(onClick = {
                deleting = false
                busy = true
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { ShareFiles.removeIncoming(event) }.isSuccess }
                    busy = false
                    if (ok) {
                        TailShare.dismiss(context, event)
                        removed()
                    } else message = R.string.ts_file_error
                }
            }) { Text(stringResource(R.string.ts_remove)) }
        }
    )
}
