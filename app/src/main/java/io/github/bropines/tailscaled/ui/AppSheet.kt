package io.github.bropines.tailscaled.ui

import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetDefaults
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * The app's modal bottom sheet: Material's, with the state every sheet here
 * asks for ([rememberFullSheetState]). A drop-in for
 * `ModalBottomSheet(onDismissRequest, sheetState = …)`, and on a handheld
 * exactly that. Every sheet of the app goes through it, so that what a
 * television needs of a sheet is said once, here — and so that the bar of what
 * a paired device makes this one say (ui/RemoteNoticeBar.kt) is the sheet's
 * while it is open: the screen's own would be dimmed under it.
 *
 * On a television it is what the theme cannot do for a sheet, which is a
 * window of its own and outside the safe area laid around a screen
 * ([LocalTvSafeArea]): the sheet is a panel inside it, short of the top edge and of the
 * bottom edge by that margin, rounded all round — not a strip that runs off the bottom
 * of the screen, where a set may cut it — and what it holds scrolls within the room that
 * leaves. And a remote has nothing to drag with, so:
 *  - it has no drag handle, which would be the first stop in every sheet, with
 *    OK on it closing what was just opened;
 *  - it follows no gestures. A sheet that follows its list's scrolling follows
 *    the remote too: moving the focus down a list scrolls it, the sheet took
 *    that for a drag and slid down the screen with its last rows (seen on the
 *    Android TV emulator in three sheets by three people);
 *  - the remote is put into it as it opens ([TvSheetEntry]): a sheet nobody
 *    asked the focus for was a window the arrows did not reach.
 * Back closes a sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppModalSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberFullSheetState(),
    properties: ModalBottomSheetProperties = ModalBottomSheetDefaults.properties,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!isTv) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = sheetState,
            properties = properties,
        ) {
            BoundedSheetContent(content)
            RemoteNoticeWindowHost()
        }
        return
    }
    val safeArea = LocalTvSafeArea.current
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        // The margin is the sheet's own, both ways: the room it may take is what is left between
        // the two, and where it rests is above the bottom margin, not on the edge.
        modifier = modifier.padding(top = safeArea.calculateTopPadding(), bottom = safeArea.calculateBottomPadding()),
        sheetState = sheetState,
        sheetGesturesEnabled = false,
        shape = MaterialTheme.shapes.extraLarge,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
        properties = properties,
    ) {
        // The room the handle gave the content above its first line.
        Spacer(Modifier.height(20.dp))
        BoundedSheetContent { TvSheetEntry(content) }
        RemoteNoticeWindowHost()
    }
}

/**
 * A sheet's content held to the room the sheet has. Content taller than the window it is in
 * (the status card's swipe choices, twelve chips twice over) never let Material's sheet settle:
 * it measured, moved and measured again every frame, 120 frames a second on a sheet nothing
 * moved on, until it was closed. Held to the sheet's height, it is cut short instead — and
 * what can be that tall scrolls on its own (a verticalScroll or a lazy list), as every sheet
 * here does.
 */
@Composable
private fun BoundedSheetContent(content: @Composable ColumnScope.() -> Unit) {
    // Material measures a sheet's content with no ceiling (a weight is ignored there), so the
    // ceiling is the window's own height, short of the room the handle and the edge take.
    // The status bar is taken off too: in landscape a sheet as tall as its content allowed
    // rose under it, the clock over its handle.
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize.height
    val statusBar = WindowInsets.statusBars.getTop(density)
    val ceiling = with(density) { (window - statusBar).toDp() } - SHEET_TOP_ROOM
    Column(if (window > 0) Modifier.heightIn(max = ceiling) else Modifier, content = content)
}

/** What a sheet keeps above its content at most: the drag handle, or a television's margin. */
private val SHEET_TOP_ROOM = 72.dp

/** How often, and how many times, a sheet that has no stop yet is offered the remote again. */
private const val SHEET_ENTRY_RETRY_MS = 150L
private const val SHEET_ENTRY_TRIES = 40

/**
 * A television's sheet content as one group the remote is sent into when the
 * sheet opens: onto its first stop, unless something in it asked for the remote
 * itself by then (`tvInitialFocus` on the row in use, a list's first row). A
 * sheet whose list arrives after a spinner has no stop at first; it is offered
 * the remote again for a few seconds, until something takes it.
 */
@Composable
private fun TvSheetEntry(content: @Composable ColumnScope.() -> Unit) {
    val entry = remember { FocusRequester() }
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(entry) {
        // A frame for the content to be placed, and for its own request to land first.
        withFrameNanos { }
        repeat(SHEET_ENTRY_TRIES) {
            if (entered) return@LaunchedEffect
            runCatching { entry.requestFocus() }
            delay(SHEET_ENTRY_RETRY_MS)
        }
    }
    Column(
        modifier = Modifier
            .focusRequester(entry)
            .onFocusChanged { if (it.hasFocus) entered = true }
            .focusGroup(),
        content = content
    )
}
