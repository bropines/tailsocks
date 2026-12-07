package io.github.bropines.tailscaled.ui
import io.github.bropines.tailscaled.R

import io.github.bropines.tailscaled.core.Changelog

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "What's new" — a bottom sheet since 6.8 (a dialog before) — showing the newest section of the bundled CHANGELOG.md, in Russian from
 * CHANGELOG_RU.md when the app is (and the file has that version).
 *
 * Shown automatically once per app version from MainActivity, and on demand
 * from the About dialog. [onDismiss] is invoked for Close, the outside tap and
 * the "Full changelog" button, where that opens a browser (where none does the button shows
 * the address and the dialog stays); the caller records the version as seen there.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ChangelogDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    // The sheet is a window of its own and would read strings in the system language: the
    // screen's context, configuration and resources go in with it (see wrapContextWithLocale).
    val resources = LocalResources.current
    var section by remember { mutableStateOf<Changelog.Section?>(null) }
    var loaded by remember { mutableStateOf(false) }

    val configuration = LocalConfiguration.current
    // The app's language, which the activity's configuration carries (see wrapContextWithLocale).
    val language = configuration.locales[0].language
    LaunchedEffect(language) {
        section = withContext(Dispatchers.IO) { Changelog.latest(context, language) }
        loaded = true
    }

    // A television has no browser as often as not: then the full list is an address and a QR code.
    val links = rememberLinkOpener()
    val fullChangelog = context.getString(R.string.whats_new_full_changelog)
    val scroll = rememberScrollState()
    val focusSpent = remember { mutableStateOf(false) }

    // Strings come from the parent context, not stringResource() — see wrapContextWithLocale().
    // A phone's sheet opens halfway, the newest lines in sight, and is pulled — or its list
    // scrolled — up to the whole screen. A television's opens whole (see AppModalSheet).
    // The changelog list's ceiling on a phone: the screen less the handle, the title and the
    // buttons above it. Fixed for the sheet's whole life (see the list below).
    val listCeiling = (configuration.screenHeightDp - 240).coerceAtLeast(200).dp
    // Halfway is the title and a line on a phone held sideways: there it opens whole.
    val short = configuration.screenHeightDp < 520
    val sheetState = if (isTv || short) rememberFullSheetState() else rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded),
    )
    AppModalSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides configuration, LocalResources provides resources) {
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.NewReleases, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        val s = section
                        Text(
                            if (s != null) context.getString(R.string.whats_new_title, s.version)
                            else context.getString(R.string.main_about_whats_new),
                            style = MaterialTheme.typography.titleLarge,
                        )
                        val date = section?.date.orEmpty()
                        if (date.isNotEmpty()) {
                            Text(date, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
                // The buttons under the title, not under the list: a sheet open halfway shows
                // its top half, and they must be in it.
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text(context.getString(R.string.action_close)) }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(onClick = {
                        if (links.open(Changelog.FULL_CHANGELOG_URL, fullChangelog)) onDismiss()
                    }) { Text(fullChangelog) }
                }
                Spacer(Modifier.height(12.dp))
                val s = section
                when {
                    !loaded -> {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            LoadingIndicator(modifier = Modifier.size(24.dp))
                        }
                    }
                    s == null -> {
                        Text(context.getString(R.string.whats_new_unavailable), color = MaterialTheme.colorScheme.outline)
                    }
                    // A phone's list composes only the lines in sight: as one column every line
                    // was laid out again on each frame of a drag, and the sheet stuttered.
                    // A height of its own, from the screen, not "what is left" of the sheet: a
                    // weight made the list's height follow the room the sheet gave it while it
                    // moved, and the sheet, measuring again, jumped between its two heights.
                    !isTv -> LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = listCeiling),
                    ) {
                        s.groups.forEachIndexed { index, group ->
                            item(key = "g$index") { ChangelogGroupTitle(group, first = index == 0) }
                            items(group.items.size, key = { "g${index}i$it" }) { i -> ChangelogItemRow(group.items[i], links) }
                        }
                    }
                    else -> Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            // The text is the one stop a remote has in it, so its arrows read the list.
                            .tvReadingPane(scroll, focusOnce = focusSpent)
                            .verticalScroll(scroll)
                    ) { ChangelogSectionBody(s, links) }
                }
            }
        }
    }
}

/** The section as one column — a television's, read with the remote through [tvReadingPane]. */
@Composable
private fun ChangelogSectionBody(section: Changelog.Section, links: LinkOpener) {
    section.groups.forEachIndexed { index, group ->
        ChangelogGroupTitle(group, first = index == 0)
        group.items.forEach { item -> ChangelogItemRow(item, links) }
    }
}

/** A group's heading ("Fixed"), with the room above it that sets it off the group before. */
@Composable
private fun ChangelogGroupTitle(group: Changelog.Group, first: Boolean) {
    if (!first) Spacer(Modifier.height(12.dp))
    if (group.title.isNotEmpty()) {
        Text(
            group.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(4.dp))
    }
}

/**
 * One bullet. A changelog link opens like every other link in the app ([links], made in the
 * parent composition): the address and its QR code where nothing can open it.
 */
@Composable
private fun ChangelogItemRow(item: Changelog.Item, links: LinkOpener) {
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val codeFg = MaterialTheme.colorScheme.onSurfaceVariant
    val linkFg = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (item.level * 16).dp, top = 2.dp, bottom = 2.dp)
    ) {
        Text(
            if (item.level == 0) "•" else "–",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(8.dp))
        val rendered = remember(item.text, codeBg, codeFg, linkFg, links) {
            Changelog.inlineMarkdown(
                item.text, codeBackground = codeBg, codeColor = codeFg,
                linkColor = linkFg, onLink = { url -> links.open(url, url) },
            )
        }
        Text(rendered, style = MaterialTheme.typography.bodyMedium)
    }
}
