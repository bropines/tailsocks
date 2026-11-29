package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import io.github.bropines.tailscaled.core.DriveEntry
import io.github.bropines.tailscaled.core.DriveKind
import io.github.bropines.tailscaled.core.DriveLocation
import io.github.bropines.tailscaled.core.TaildriveAccess

/*
 * The screen for the 6.5.2 release notes: leaving Taildrive's browser by the back gesture, its list
 * of devices sliding off over the Files tab beneath (dimmed a little, as the app draws it). Made-up
 * devices and folders; English and Russian.
 */

private const val SHORT = "spec:width=411dp,height=600dp,dpi=420"

private val tailnet = DriveLocation(listOf("tail4a2c9.ts.net"))
private val devices = listOf(
    DriveEntry("homelab-nas", DriveKind.DEVICE),
    DriveEntry("desktop-home", DriveKind.DEVICE),
    DriveEntry("macbook-air", DriveKind.DEVICE),
)
private val shares = TaildriveDemo(
    shares = listOf(LocalShare("Downloads", "/storage/emulated/0/Download"), LocalShare("Camera", "/storage/emulated/0/DCIM/Camera")),
    policy = TaildriveAccess.Report(known = true, canShare = true, canAccess = true),
)

@PreviewTest
@Preview(name = "en", device = SHORT, locale = "en")
@Preview(name = "ru", device = SHORT, locale = "ru")
@Composable
fun ReleaseLeaveBrowser() = Showcase {
    val leaving = PredictiveBackState().apply { progress = 1f; exit = 0.45f }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalTaildriveDemo provides shares) { TaildriveScreen(onBack = {}) }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
        TaildriveBrowserContent(tailnet, BrowserPhase.Listed(devices), null, null, DriveBrowserActions.None,
            Modifier.fillMaxSize().predictiveBackPreview(leaving))
    }
}
