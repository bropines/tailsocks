package io.github.bropines.tailscaled.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import kotlinx.coroutines.*

/** Private destination of the single Android share target. */
class TailShareImportActivity : FilesHostActivity()

internal data class ShareDraft(val text: String = "", val files: List<Uri> = emptyList())

internal fun shareDraft(context: Context, intent: Intent, forTaildrop: Boolean = false): ShareDraft? = runCatching {
    val clip = intent.clipData
    require(forTaildrop || clip == null || clip.itemCount <= ShareFiles.MAX_BATCH)
    val grantedItems = if (clip == null) emptySet() else (0 until clip.itemCount).mapNotNullTo(linkedSetOf()) { clip.getItemAt(it).uri }
    val uris = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> return null
    }.ifEmpty { grantedItems.toList() }
    if (uris.isNotEmpty()) {
        // EXTRA_STREAM is sender-controlled. Only read an explicit URI grant represented
        // in this intent, even if the app can access the same file via broader permissions.
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        require(intent.flags and read != 0 && (forTaildrop || uris.size <= ShareFiles.MAX_BATCH))
        require(uris.all { uri ->
            uri in grantedItems && ShareFiles.allowed(context, uri) &&
                context.checkUriPermission(uri, Process.myPid(), Process.myUid(), read) == PackageManager.PERMISSION_GRANTED
        })
    }
    val text = (intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
        ?: clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text)?.toString().orEmpty()
    require(text.toByteArray().size <= 65536 && (text.isNotBlank() || uris.isNotEmpty()))
    ShareDraft(text, uris.distinct())
}.getOrNull()

internal fun TextFieldValue.pasteSelection(value: String): TextFieldValue {
    val start = selection.min
    return TextFieldValue(text.replaceRange(start, selection.max, value), TextRange(start + value.length))
}

internal class Preparation(val label: String, val self: String, val peer: String) {
    var bytes by mutableLongStateOf(-1L)
    var job: Job? = null
}

// Keep temporary grants and drafts in memory only. Only completed private snapshots
// can be retried after process death. Never retain an Activity in a staging job.
internal class ShareComposeModel : ViewModel() {
    var owner: String? = null
    var selected by mutableStateOf<Set<Uri>>(emptySet())

    fun choose(uris: List<Uri>, tree: Uri? = null) {
        attach = false
        folder = tree
        selected = uris.toSet()
        draft = draft.copy(files = selected.toList())
        problem = 0
    }

    var attach by mutableStateOf(false)
    val preparing = mutableStateListOf<Preparation>()
    var problem by mutableIntStateOf(0)
    var draft by mutableStateOf(ShareDraft())
    var folder by mutableStateOf<Uri?>(null)
    var peer by mutableStateOf("")
    var link by mutableStateOf(true)
    var editing by mutableStateOf(false)
    private var initialized = false

    fun initialize(input: ShareDraft, initialPeer: String?) {
        if (initialized) return
        initialized = true
        selected = input.files.toSet()
        editing = input.text.isNotBlank()
        draft = input
        peer = initialPeer.orEmpty()
        link = input.text.isBlank() || ShareLink.scheme(input.text) != null
    }

    var sendingText by mutableStateOf(false)
    var receipt by mutableStateOf<ShareReply?>(null)

    fun sendText(app: Context, state: ShareReply, target: ShareRecipient, value: String, asLink: Boolean) {
        if (sendingText) return
        val profile = owner ?: return
        sendingText = true
        receipt = null
        viewModelScope.launch {
            try {
                receipt = withContext(Dispatchers.IO) {
                    if (AccountManager.activeId(app) != profile) ShareReply()
                    else runCatching {
                        val route = requireNotNull(ShareRoutes.resolve(state, target.peer))
                        AppJson.decodeFromString<ShareReply>(TailShare.send(route, value, asLink))
                    }.getOrDefault(ShareReply())
                }
            } finally {
                sendingText = false
            }
        }
    }

    fun prepare(app: Context, state: ShareReply, batch: List<ShareSource>, snapshot: Boolean, prehash: Boolean) {
        if (batch.isEmpty() || preparing.size >= 2) return
        val caption = ShareCaption.selected(attach, draft.text, link)
        if (attach && caption == null) return
        val task = Preparation(batch.first().name, state.self, peer)
        problem = 0
        preparing.add(task)
        choose(emptyList())
        task.job = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    var last = 0L
                    val route = requireNotNull(ShareRoutes.resolve(state, task.peer))
                    ShareQueue.stage(app, state, route.peer, batch, caption, snapshot, prehash) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - last >= 500) {
                            task.bytes = it
                            last = now
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                problem = R.string.ts_file_error
                if (draft.files.isEmpty() && task.peer == peer) {
                    selected = batch.map { it.uri }.toSet()
                    draft = draft.copy(files = selected.toList())
                    folder = batch.singleOrNull()?.takeIf { it.folder }?.uri
                }
            } finally {
                preparing.remove(task)
            }
        }
    }
}

@Composable
internal fun SharePreparations(model: ShareComposeModel, self: String) {
    for (task in model.preparing.filter { it.self == self }) {
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(task.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (task.bytes < 0) Text(stringResource(R.string.ts_opening))
                else Text(stringResource(R.string.ts_staging, Formatter.formatFileSize(LocalContext.current, task.bytes)))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick = { task.job?.cancel() }) { Text(stringResource(R.string.ts_stop_staging)) }
            }
        }
    }
}

@Composable
internal fun ShareComposer(
    model: ShareComposeModel, state: ShareReply, ready: Boolean, preview: Boolean = false,
    send: (String, Boolean) -> Unit
) {
    val context = LocalContext.current
    val clip = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val text = model.draft.text
    val link = model.link
    val uris = model.draft.files
    val folder = model.folder
    val selected = model.selected
    // Keep selection in memory only, just like the draft. Never save clipboard data to a Bundle.
    var field by remember(model) { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    var sources by remember(uris, folder) { mutableStateOf(emptyList<ShareSource>()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { result ->
        if (result.isNotEmpty()) {
            if (result.size <= ShareFiles.MAX_BATCH) { model.choose(result) } else model.problem = R.string.ts_limit
        }
    }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { result ->
        if (result != null) { model.choose(listOf(result), result) }
    }
    if (!preview) LaunchedEffect(uris, folder) {
        if (uris.isNotEmpty()) {
            val result = withContext(Dispatchers.IO) { runCatching { uris.map { if (it == folder) ShareFolder.describe(context, it) else ShareFiles.describe(context, it) } } }
            if (result.isFailure) model.problem = R.string.ts_file_error
            sources = result.getOrDefault(emptyList())
        }
    }
    fun paste() {
        scope.launch {
            // Only a user tap reads the clipboard. Never coerce URIs into text or follow a URI in text.
            val item = runCatching { clip.getClipEntry()?.clipData?.getItemAt(0) }.getOrNull()
            val value = item?.text?.toString()
            val image = item?.uri?.takeIf { value.isNullOrBlank() }?.let { uri ->
                withContext(Dispatchers.IO) {
                    runCatching {
                        require(ShareFiles.allowed(context, uri))
                        require(context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED)
                        require(ShareFiles.mime(context.contentResolver.getType(uri)).startsWith("image/"))
                        uri
                    }.getOrNull()
                }
            }
            when {
                image != null && model.draft.files.isNotEmpty() -> model.problem = R.string.ts_clip_image_conflict
                image != null -> {
                    model.choose(listOf(image))
                    model.problem = 0
                }
                !value.isNullOrBlank() -> {
                    field = field.pasteSelection(value)
                    model.draft = model.draft.copy(text = field.text)
                    model.problem = 0
                }
                else -> model.problem = R.string.ts_clip_empty
            }
        }
    }
    val clipboard = Feature.CLIPBOARD_ACTIONS.offered()
    fun pick(type: String) {
        model.problem = if (picker.tryLaunch(arrayOf(type))) 0 else R.string.ts_file_error
    }
    TaildropSectionHeading(stringResource(R.string.ts_what), null)
    val photos = folder == null && sources.isNotEmpty() && sources.all { it.mime.startsWith("image/") }
    val audio = folder == null && sources.isNotEmpty() && sources.all { it.mime.startsWith("audio/") }
    ShareTiles(buildList {
        add(ShareTile(Icons.Default.Description, R.string.ts_files, uris.isNotEmpty() && folder == null && !photos && !audio) { pick("*/*") })
        add(ShareTile(Icons.Default.Image, R.string.ts_photos, photos) { pick("image/*") })
        add(ShareTile(Icons.Default.Folder, R.string.ts_tree_tile, folder != null) {
            model.problem = if (treePicker.tryLaunch(null)) 0 else R.string.ts_file_error
        })
        add(ShareTile(Icons.Default.TextFields, R.string.ts_text, model.editing && !link) {
            model.editing = true
            model.link = false
        })
        add(ShareTile(Icons.Default.Link, R.string.ts_url, model.editing && link) {
            model.editing = true
            model.link = true
        })
        add(ShareTile(Icons.Default.AudioFile, R.string.ts_audio, audio) { pick("audio/*") })
    })
    if (model.problem != 0) Text(stringResource(model.problem), color = MaterialTheme.colorScheme.error)
    if (uris.isNotEmpty()) {
        if (folder != null) Text(stringResource(R.string.ts_folder_help))
        Text(stringResource(R.string.ts_selection), style = MaterialTheme.typography.titleMedium)
        if (sources.isEmpty() && model.problem == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
        TaildropGroup {
            for (source in sources) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = source.uri in selected, onCheckedChange = {
                        model.selected = if (it) selected + source.uri else selected - source.uri
                    })
                    Column(Modifier.weight(1f)) {
                        Text(source.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(source.mime + " · " + source.uri.authority.orEmpty(), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            TextButton(onClick = { model.choose(emptyList()) }) { Text(stringResource(R.string.ts_clear_files)) }
        }
    }
    val limit = if (link) 16384 else 65536
    val tooLarge = text.toByteArray().size > limit
    if (model.editing || text.isNotEmpty()) OutlinedTextField(
        value = field,
        onValueChange = {
            field = it
            model.draft = model.draft.copy(text = it.text)
            if (model.problem == R.string.ts_clip_empty || model.problem == R.string.ts_clip_image_conflict) model.problem = 0
        },
        trailingIcon = if (clipboard) ({
            IconButton(onClick = { paste() }, enabled = !preview) {
                Icon(Icons.Default.ContentPaste, stringResource(R.string.ts_paste))
            }
        }) else null,
        singleLine = link, maxLines = if (link) 1 else 6,
        modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(if (link) R.string.ts_url else R.string.ts_text)) },
        isError = tooLarge
    )
    if (tooLarge) Text(stringResource(R.string.ts_too_large, limit))
    if (uris.isNotEmpty()) {
        val validCaption = remember(model.attach, text, link) {
            !model.attach || ShareCaption.selected(true, text, link) != null
        }
        if (model.editing || text.isNotEmpty()) Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.fillMaxWidth().toggleable(model.attach, role = Role.Checkbox) { model.attach = it }
                .padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Checkbox(checked = model.attach, onCheckedChange = null)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(if (link) R.string.ts_attach_url else R.string.ts_attach_text),
                        style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.ts_attach_hint), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (!validCaption) Text(stringResource(R.string.ts_attach_invalid), color = MaterialTheme.colorScheme.error)
        val prefs = remember(state.self) {
            context.getSharedPreferences("tailshare_send", Context.MODE_PRIVATE)
        }
        val copyKey = "snapshot_${state.self}"
        val hashKey = "prehash_${state.self}"
        var snapshot by remember(copyKey) { mutableStateOf(prefs.getBoolean(copyKey, false)) }
        var prehash by remember(hashKey) { mutableStateOf(prefs.getBoolean(hashKey, false)) }
        if (selected.size == 1 && folder == null && !model.attach) {
            var expanded by remember { mutableStateOf(false) }
            TextButton(onClick = { expanded = !expanded }) {
                Icon(Icons.Default.Tune, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (snapshot || prehash) R.string.ts_send_options else R.string.ts_fast))
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            }
            if (expanded) Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column {
                    SendOption(snapshot, R.string.ts_snapshot, R.string.ts_snapshot_hint) {
                        snapshot = it
                        prefs.edit().putBoolean(copyKey, it).apply()
                    }
                    SendOption(prehash, R.string.ts_prehash, R.string.ts_prehash_hint) {
                        prehash = it
                        prefs.edit().putBoolean(hashKey, it).apply()
                    }
                }
            }
        } else if (selected.isNotEmpty()) {
            Text(stringResource(R.string.ts_batch_hint), style = MaterialTheme.typography.bodySmall)
        }
        Button(modifier = Modifier.fillMaxWidth(),
            enabled = ready && validCaption && model.preparing.size < 2 && sources.isNotEmpty() && selected.isNotEmpty(),
            onClick = { model.prepare(context.applicationContext, state, sources.filter { it.uri in selected }, snapshot, prehash) }
        ) {
            Text(if (selected.size == 1 && folder == null && !model.attach) stringResource(R.string.ts_send_one)
                else stringResource(if (model.attach) R.string.ts_enqueue_bundle else R.string.ts_enqueue, selected.size))
        }
    }
    if ((model.editing || text.isNotEmpty()) && (uris.isEmpty() || (!model.attach && text.isNotBlank()))) {
        Button(modifier = Modifier.fillMaxWidth(), enabled = ready && text.isNotBlank() && !tooLarge, onClick = {
            send(if (link) text.trim() else text, link)
        }) { Text(stringResource(when {
            uris.isNotEmpty() -> R.string.ts_send_separate
            link -> R.string.ts_send
            else -> R.string.ts_send_text
        })) }
    }
}

@Composable
internal fun ShareQueueList(state: ShareReply, history: Boolean = false, peers: Map<String, String> = emptyMap(), cancel: (String, Boolean) -> Unit) {
    val map by ShareQueue.items.collectAsState()
    val work = map.values.filter { it.job.dir == state.dir && it.job.self == state.self && it.status != "removing" && (it.status !in setOf("queued", "sending")) == history }
    if (work.isEmpty()) return
    TaildropSectionHeading(stringResource(R.string.ts_queue), work.size)
    TaildropGroup {
        for ((index, item) in work.asReversed().withIndex()) key(item.job.uuid) {
            val job = item.job
            val delivered = item.status == "delivered"
            var expanded by remember(job.uuid) { mutableStateOf(false) }
            val device = peers[state.links.entries.firstOrNull { it.value == job.peer }?.key ?: job.peer]
            if (index != 0) TaildropRowDivider()
            TransferRow(job.name, job.peer, device, job.size, when {
                delivered -> Icons.Default.CheckCircle
                item.status == "paused" -> Icons.Default.Pause
                item.status in setOf("sending", "queued") -> Icons.Default.Upload
                else -> Icons.Default.ErrorOutline
            }, if (delivered) stringResource(R.string.ts_delivered) else null,
                failed = item.status !in setOf("sending", "queued", "paused", "delivered"),
                expanded = expanded.takeIf { delivered }) { expanded = !expanded }
            if (!delivered || expanded) Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (item.status) {
                    "sending" -> {
                        ShareProgress(item.done, item.total, item.rate, item.eta, item.phase)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { cancel(job.uuid, false) }) { Text(stringResource(R.string.ts_pause)) }
                            TextButton(onClick = { cancel(job.uuid, true) }) { Text(stringResource(R.string.ts_cancel)) }
                        }
                    }
                    "delivered" -> Unit
                    "queued" -> Text(stringResource(R.string.ts_queued))
                    "remove_failed" -> Text(stringResource(R.string.ts_file_error))
                    else -> {
                        Text(stringResource(when (item.status) {
                            "paused" -> R.string.transfer_paused
                            "rejected" -> R.string.ts_error_rejected
                            "unpaired" -> R.string.ts_error_unpaired
                            "busy" -> R.string.ts_error_busy
                            "expired" -> R.string.ts_error_expired
                            "invalid_file" -> R.string.ts_file_error
                            else -> R.string.ts_lost
                        }), color = if (item.status == "paused") MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                        if (item.direct) Text(stringResource(R.string.ts_reselect), style = MaterialTheme.typography.bodySmall)
                        else Button(enabled = job.matches(state), onClick = { ShareQueue.retry(item, state) }) {
                            Text(stringResource(if (job.hadCaption) R.string.ts_retry_files else R.string.ts_retry))
                        }
                    }
                }
                if (item.status != "sending") TextButton(onClick = { ShareQueue.forget(item) }) {
                    Text(stringResource(if (item.status == "delivered" || item.direct) R.string.ts_dismiss else R.string.ts_remove_job))
                }
            }
        }
    }
}

@Composable
private fun SendOption(value: Boolean, title: Int, hint: Int, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = change).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(hint), style = MaterialTheme.typography.bodySmall)
        }
        Switch(value, null)
    }
}

@Composable
internal fun ShareProgress(done: Long, size: Long, rate: Long, eta: Long, phase: SharePhase? = null) {
    val verifying = size > 0 && done == size
    Text(stringResource(when {
        phase == SharePhase.RETRYING -> R.string.ts_retrying
        verifying -> if (phase == null) R.string.ts_verifying else R.string.ts_confirming
        phase == SharePhase.HASHING -> R.string.ts_hashing
        phase == SharePhase.OFFERING -> R.string.ts_offering
        else -> R.string.ts_transfer
    }), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    if (verifying || size == 0L || (phase != null && phase != SharePhase.TRANSFERRING)) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val context = LocalContext.current
    Text(Formatter.formatFileSize(context, done) + " / " + Formatter.formatFileSize(context, size))
    if (rate > 0) Text(stringResource(R.string.ts_rate, Formatter.formatFileSize(context, rate),
        android.text.format.DateUtils.formatElapsedTime(eta.coerceAtLeast(0))), style = MaterialTheme.typography.bodySmall)
    LinearProgressIndicator(
        progress = { (done.toFloat() / size.coerceAtLeast(1)).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth()
    )
}
