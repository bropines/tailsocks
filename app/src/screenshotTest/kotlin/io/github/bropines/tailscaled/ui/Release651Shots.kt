package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import io.github.bropines.tailscaled.core.DriveEntry
import io.github.bropines.tailscaled.core.DriveKind
import io.github.bropines.tailscaled.core.DriveLocation

/*
 * The screen for the 6.5.1 release notes: the back gesture halfway out of a Taildrive folder, the
 * real parent folder under it. On the made-up tailnet of the other Taildrive previews; English and
 * Russian, for the two halves of the notes.
 */

private const val SHORT = "spec:width=411dp,height=560dp,dpi=420"

private val nas = DriveLocation(listOf("tail4a2c9.ts.net", "homelab-nas"))
private val shares = listOf(
    DriveEntry("Movies", DriveKind.FOLDER),
    DriveEntry("Music", DriveKind.FOLDER),
    DriveEntry("Photos", DriveKind.FOLDER),
    DriveEntry("Backups", DriveKind.FOLDER),
)
private val films = listOf(
    DriveEntry("Season 2", DriveKind.FOLDER),
    DriveEntry("Arrival (2016).mp4", DriveKind.VIDEO, 3_400_000_000),
    DriveEntry("Dune.2021.mkv", DriveKind.VIDEO, 19_800_000_000),
    DriveEntry("poster.jpg", DriveKind.IMAGE, 1_258_291),
)

@PreviewTest
@Preview(name = "en", device = SHORT, locale = "en")
@Preview(name = "ru", device = SHORT, locale = "ru")
@Composable
fun ReleaseFolderBack() = Showcase {
    val halfway = PredictiveBackState().apply { progress = 1f; exit = 0.5f }
    Box(Modifier.fillMaxSize()) {
        TaildriveBrowserContent(nas, BrowserPhase.Listed(shares), "Movies", null, DriveBrowserActions.None, Modifier.fillMaxSize())
        TaildriveBrowserContent(nas.child("Movies"), BrowserPhase.Listed(films), null, null, DriveBrowserActions.None,
            Modifier.fillMaxSize().predictiveBackPreview(halfway))
    }
}
