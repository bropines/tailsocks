package io.github.bropines.tailscaled.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.GlobalSettings

internal enum class FileSendMethod(val label: Int) {
    ASK(R.string.send_ask), DROP(R.string.peer_taildrop_caption), SHARE(R.string.tailshare);

    fun save(context: Context) = GlobalSettings.setString(context, KEY, name)

    // Remember the transport only. A caption needs an explicit choice before discarding it.
    fun resolve(hasFiles: Boolean, hasText: Boolean = false, dropBlocked: Boolean = false): FileSendMethod = when {
        !hasFiles -> SHARE
        this == DROP && (hasText || dropBlocked) -> ASK
        else -> this
    }

    companion object {
        const val KEY = "file_send_method"
        fun read(context: Context): FileSendMethod {
            val value = GlobalSettings.getString(context, KEY, ASK.name)
            return entries.firstOrNull { it.name == value } ?: ASK
        }
    }
}

@Composable
internal fun FileSendSetting() {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf(false) }
    var method by remember { mutableStateOf(FileSendMethod.read(context)) }
    val title = stringResource(R.string.send_method)
    SettingsClickableItem(stringResource(R.string.send_method), stringResource(method.label), Icons.Default.Send) { open = true }
    if (open) PickerSheet(
        title = title,
        options = listOf(
            PickerOption(FileSendMethod.ASK, stringResource(R.string.send_ask), Icons.Default.HelpOutline,
                stringResource(R.string.send_method_hint)),
            PickerOption(FileSendMethod.DROP, stringResource(R.string.peer_taildrop_caption), Icons.Default.Send),
            PickerOption(FileSendMethod.SHARE, stringResource(R.string.tailshare), Icons.Default.Share)
        ),
        selected = method,
        onPick = { method = it; it.save(context) },
        onDismiss = { open = false }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileSendChoice(
    onDismiss: () -> Unit,
    blocked: String? = null,
    caption: Boolean = false,
    onChoose: (FileSendMethod) -> Unit
) {
    val context = LocalContext.current
    var persist by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.send_method)
    val rememberLabel = stringResource(R.string.send_remember)
    val drop = stringResource(R.string.peer_taildrop_caption)
    val share = stringResource(R.string.tailshare)
    val dropHint = blocked ?: stringResource(if (caption) R.string.send_no_caption else R.string.send_drop_hint)
    val shareHint = stringResource(R.string.send_share_hint)
    fun choose(value: FileSendMethod) {
        if (persist) value.save(context)
        onChoose(value)
    }
    AppModalSheet(onDismissRequest = onDismiss, sheetState = rememberFullSheetState()) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(title, Modifier.padding(start = 8.dp, bottom = 16.dp), style = MaterialTheme.typography.titleLarge)
            listOf(FileSendMethod.DROP, FileSendMethod.SHARE).forEach { method ->
                val isDrop = method == FileSendMethod.DROP
                val enabled = !isDrop || blocked == null
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button) { choose(method) }
                        .padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Icon(if (isDrop) Icons.Default.Send else Icons.Default.Share, null,
                            tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                        Column(Modifier.weight(1f)) {
                            Text(if (isDrop) drop else share, style = MaterialTheme.typography.titleMedium)
                            Text(if (isDrop) dropHint else shareHint, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (enabled) Icon(Icons.Default.ChevronRight, null)
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(Modifier.fillMaxWidth().toggleable(persist, role = Role.Checkbox) { persist = it }
                .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(persist, onCheckedChange = null)
                Spacer(Modifier.width(16.dp))
                Text(rememberLabel)
            }
        }
    }
}
