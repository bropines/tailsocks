package io.github.bropines.tailscaled.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.DownloadMode
import io.github.bropines.tailscaled.core.DownloadSlots
import io.github.bropines.tailscaled.core.GlobalSettings
import io.github.bropines.tailscaled.core.ReceiveFolder
import io.github.bropines.tailscaled.core.TaildriveDownloadFolder
import io.github.bropines.tailscaled.core.TaildriveDownloads
import io.github.bropines.tailscaled.core.TaildropFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Settings → Sharing & access → Storage: where Taildrive downloads go (core/TaildriveDownloadFolder.kt).
 * Three inline choices: the Taildrop folder, the default, which needs no picker and nothing
 * to allow; ask every time; or a folder chosen once. Choosing the last opens the picker, and only a
 * folder actually picked changes the setting. [taildropFolder] is Taildrop's own setting, as the
 * page holds it.
 */
@Composable
internal fun TaildriveDownloadFolderRow(taildropFolder: ReceiveFolder?) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(TaildriveDownloadFolder.mode(context)) }
    var chosen by remember { mutableStateOf(TaildriveDownloadFolder.chosen(context)) }
    // Taildrop's folder as the row above has it now: changed there, it changes here.
    val taildrop = remember(taildropFolder) { TaildriveDownloadFolder.sameAsTaildrop(taildropFolder) }
    // Both folders by the names the user knows them, as the Taildrop row above names its own.
    val chosenLabel by produceState(chosen?.let(TaildropFolder::quickLabel), chosen) {
        value = chosen?.let { TaildropFolder.quickLabel(it) ?: withContext(Dispatchers.IO) { TaildropFolder.label(context, it) } }
    }
    val taildropLabel by produceState(taildrop?.let(TaildropFolder::quickLabel), taildrop) {
        value = taildrop?.let { TaildropFolder.quickLabel(it) ?: withContext(Dispatchers.IO) { TaildropFolder.label(context, it) } }
    }
    val picker = rememberDownloadFolderAsk()
    val pick = {
        picker.ask { picked ->
            TaildriveDownloadFolder.set(context, picked)
            chosen = picked
            mode = DownloadMode.FOLDER
        }
    }
    val note = when (mode) {
        DownloadMode.SAME_AS_TAILDROP -> stringResource(R.string.taildrive_download_folder_taildrop_format, taildropLabel ?: "…")
        DownloadMode.ASK -> stringResource(R.string.taildrive_download_mode_ask_note)
        DownloadMode.FOLDER -> stringResource(R.string.taildrive_download_folder_set_format, chosenLabel ?: "…")
    }
    ModeTiles(
        title = stringResource(R.string.taildrive_download_folder_title),
        choices = listOf(
            ModeChoice(DownloadMode.SAME_AS_TAILDROP, stringResource(R.string.taildrive_tile_taildrop), Icons.Default.Download),
            ModeChoice(DownloadMode.ASK, stringResource(R.string.taildrive_tile_ask), Icons.Default.QuestionMark),
            ModeChoice(DownloadMode.FOLDER, stringResource(R.string.taildrive_tile_folder), Icons.Default.FolderOpen),
        ),
        selected = mode,
        description = note + "\n" + stringResource(R.string.taildrive_download_mode_picker_help),
        reselectable = DownloadMode.FOLDER,
    ) { choice ->
        if (choice == DownloadMode.FOLDER) {
            // Keep the old selection if the system picker is cancelled.
            pick()
        } else {
            TaildriveDownloadFolder.setMode(context, choice)
            mode = choice
        }
    }
}

/**
 * Settings → Sharing & access → Storage, under the folder: how many files a download reads at once
 * ([DownloadSlots], core/TaildriveDownloadQueue.kt), across every download queued. A choice of four
 * in a sheet; a change frees or takes slots as soon as a file ends, and a raise starts files at once.
 */
@Composable
internal fun TaildriveParallelRow() {
    val context = LocalContext.current
    var count by remember { mutableIntStateOf(GlobalSettings.getTaildriveParallelDownloads(context)) }
    var picking by remember { mutableStateOf(false) }
    SettingsClickableItem(
        stringResource(R.string.taildrive_parallel_title),
        pluralStringResource(R.plurals.taildrive_parallel_desc, count, count),
        Icons.Default.Layers
    ) { picking = true }
    if (picking) {
        // Resolved here: the sheet is a window of its own and would look its words up in the
        // system language — see wrapContextWithLocale().
        val notes = mapOf(
            1 to stringResource(R.string.taildrive_parallel_one),
            2 to stringResource(R.string.taildrive_parallel_two),
            3 to stringResource(R.string.taildrive_parallel_three),
            4 to stringResource(R.string.taildrive_parallel_four),
        )
        PickerSheet(
            title = stringResource(R.string.taildrive_parallel_title),
            options = DownloadSlots.CHOICES.map { PickerOption(it, it.toString(), supporting = notes[it]) },
            selected = count,
            onPick = { picked ->
                if (picked != count) {
                    count = picked
                    GlobalSettings.setTaildriveParallelDownloads(context, picked)
                    TaildriveDownloads.slotsChanged()
                }
            },
            onDismiss = { picking = false }
        )
    }
}
