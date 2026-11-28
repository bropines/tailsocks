package io.github.bropines.tailscaled.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest

/*
 * The screen for the 6.5.0 release notes: Apps in the tunnel in "Only selected" mode, two of
 * the made-up apps chosen. In English and Russian, for the two halves of the notes.
 */

private const val SHORT = "spec:width=411dp,height=620dp,dpi=420"

@PreviewTest
@Preview(name = "en", device = SHORT, locale = "en")
@Preview(name = "ru", device = SHORT, locale = "ru")
@Composable
fun ReleaseOnlySelectedApps() = Showcase {
    TunExcludedAppsScreen(onBack = {}, initialApps = demoApps, previewInclude = setOf("org.telegram.messenger", "com.google.android.youtube"))
}
