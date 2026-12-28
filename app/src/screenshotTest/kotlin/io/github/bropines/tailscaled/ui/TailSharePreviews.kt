package io.github.bropines.tailscaled.ui

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import io.github.bropines.tailscaled.core.ShareActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.bropines.tailscaled.R
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import com.android.tools.screenshot.PreviewTest
import io.github.bropines.tailscaled.core.SharePhase
import io.github.bropines.tailscaled.core.ShareReply
import io.github.bropines.tailscaled.ui.theme.TailSocksTheme

@Composable
private fun WithShareRegistry(content: @Composable () -> Unit) {
    val owner = remember {
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) = Unit
            }
        }
    }
    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner, content = content)
}

@PreviewTest
@Preview(name = "share-pair", widthDp = 393, heightDp = 790, locale = "ru")
@Composable
fun TailSharePairPreview() {
    WithShareRegistry {
        TailSocksTheme(appTheme = "light", themePreset = "emerald", dynamicColorEnabled = false) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SharePairing(ShareReply(self = "phone"), emptyMap(), true, 0, {}, {}, null, {})
                }
            }
        }
    }
}

@PreviewTest
@Preview(name = "share-options", widthDp = 320, heightDp = 440, locale = "ru")
@Composable
fun TailShareOptionsPreview() {
    TailSocksTheme(appTheme = "light", themePreset = "emerald", dynamicColorEnabled = false) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ShareActionSettings(ShareActions()) {}
                FileStartChoice()
                TaildropGroup {
                    ShareRow(stringResource(R.string.ts_add_device), Icons.Default.QrCodeScanner,
                        stringResource(R.string.ts_pair_hint)) {}
                }
            }
        }
    }
}

@PreviewTest
@Preview(name = "share-compact", widthDp = 320, heightDp = 810, locale = "ru")
@Preview(name = "share-en", widthDp = 393, heightDp = 810, locale = "en")
@Composable
fun TailShareComposerPreview() {
    WithShareRegistry {
        TailSocksTheme(appTheme = "dark", themePreset = "emerald", dynamicColorEnabled = false) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SharePageTiles(SharePage.SEND, 0) {}
                    ElevatedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Photos.zip", style = MaterialTheme.typography.titleSmall)
                            ShareProgress(8192, 8192, 0, 0, SharePhase.VERIFYING)
                        }
                    }
                    ShareRecipients(emptyMap(), setOf("workstation"), "workstation", true, {}, {})
                    val model = remember { ShareComposeModel().apply { initialize(ShareDraft("https://example.org"), null) } }
                    ShareComposer(model, ShareReply(), true) { _, _ -> }
                }
            }
        }
    }
}

@PreviewTest
@Preview(name = "files-share-compact", widthDp = 320, heightDp = 190, locale = "ru")
@Preview(name = "files-share-large-type", widthDp = 393, heightDp = 230, fontScale = 1.3f, locale = "ru")
@Composable
fun TailShareNavigationPreview() {
    TailSocksTheme(appTheme = "dark", themePreset = "emerald", dynamicColorEnabled = false) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                FilesHubTabs(
                    selected = 2,
                    position = { 2f },
                    onSelect = {},
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
                SharePageTiles(SharePage.INBOX, 105) {}
            }
        }
    }
}
