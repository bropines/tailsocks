package io.github.bropines.tailscaled.ui

import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.MainItem
import io.github.bropines.tailscaled.core.MainLayout

private data class MainSearchBlockRow(
    val item: MainItem,
    val title: String,
    val desc: String,
    val icon: ImageVector,
    val onScreen: Boolean,
    val unavailable: String?,
)

/** An item can be part of the layout without having anything to draw yet. */
internal fun mainSearchUnavailable(item: MainItem, placed: Boolean, visible: Boolean): Int? = when {
    item.isTile || !placed || visible -> null
    item == MainItem.MANAGED -> R.string.main_layout_when_managing
    else -> R.string.main_layout_when_connected
}

private data class MainSearchStrings(
    val title: String,
    val placeholder: String,
    val clear: String,
    val groupBlocks: String,
    val groupHidden: String,
    val groupSettings: String,
    val hiddenHint: String,
    val add: String,
    val onScreen: String,
    val emptyFormat: String,
)

/**
 * Unified pull-down quick search sheet for the main screen:
 *  A. Main screen blocks & features (hidden/unplaced items shown immediately when empty;
 *     both + and long press add the item and open the editor).
 *  B. All app settings via [SettingsCatalog] + [rememberSettingsSearch], jumping straight
 *     to the target section/row in [SettingsActivity].
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun MainSearchSheet(
    layout: MainLayout,
    itemOffered: (MainItem) -> Boolean,
    blockShows: (MainItem) -> Boolean,
    tv: Boolean = isTv,
    onOpenItem: (MainItem) -> Unit,
    onAddAndEdit: (MainItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var query by rememberSaveable { mutableStateOf("") }
    var pendingRowId by remember { mutableStateOf<String?>(null) }

    val settingsSearch = rememberSettingsSearch(
        initialRow = null,
        initialQuery = null,
        open = { section ->
            val rowId = pendingRowId
            pendingRowId = null
            onDismiss()
            context.startActivity(
                Intent(context, SettingsActivity::class.java).apply {
                    putExtra(SettingsActivity.EXTRA_OPEN_SECTION, section)
                    if (rowId != null) putExtra(SettingsActivity.EXTRA_OPEN_ROW, rowId)
                }
            )
        },
    )
    LaunchedEffect(query) {
        settingsSearch.query = query
    }

    // Resolve all strings in parent composition (wrapContextWithLocale safety).
    val labels = MainSearchStrings(
        title = stringResource(R.string.main_search_title),
        placeholder = stringResource(R.string.main_search_placeholder),
        clear = stringResource(R.string.main_search_clear),
        groupBlocks = stringResource(R.string.main_search_group_blocks),
        groupHidden = stringResource(R.string.main_search_group_hidden),
        groupSettings = stringResource(R.string.main_search_group_settings),
        hiddenHint = stringResource(R.string.main_search_hidden_hint),
        add = stringResource(R.string.main_search_add),
        onScreen = stringResource(R.string.main_search_on_screen),
        emptyFormat = stringResource(R.string.main_search_empty),
    )

    val firstUnusedSpacer = MainItem.entries.firstOrNull { it.isSpacer && it !in layout && itemOffered(it) }
    val allBlocks = MainItem.entries
        .filter { itemOffered(it) && (!it.isSpacer || it == firstUnusedSpacer) }
        .map { item ->
            val spec = item.spec(tv)
            MainSearchBlockRow(
                item = item,
                title = stringResource(spec.title),
                desc = stringResource(spec.desc),
                icon = spec.icon,
                onScreen = item in layout,
                unavailable = mainSearchUnavailable(item, item in layout, blockShows(item))?.let { stringResource(it) },
            )
        }

    val trimmed = query.trim()
    val matchingBlocks = remember(allBlocks, trimmed) {
        if (trimmed.isEmpty()) {
            // When query is empty, surface hidden/unplaced blocks right away.
            allBlocks.filter { !it.onScreen }
        } else {
            val needle = trimmed.lowercase()
            allBlocks
                .filter {
                    it.title.lowercase().contains(needle) ||
                        it.desc.lowercase().contains(needle) ||
                        it.item.id.lowercase().contains(needle)
                }
                // Show hidden items first so adding them is effortless, then on-screen items.
                .sortedBy { it.onScreen }
        }
    }

    val settingRows: List<SettingsSearchRow> = remember(settingsSearch.results, trimmed) {
        val groups = settingsSearch.results?.groups.orEmpty()
        groups.flatMap { it.rows }.distinctBy { it.id }
    }

    val focusRequester = remember { FocusRequester() }
    val markStyle = SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)

    AppModalSheet(onDismissRequest = onDismiss) {
        LaunchedEffect(Unit) {
            repeat(2) { withFrameNanos { } }
            runCatching { focusRequester.requestFocus() }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = 12.dp),
        ) {
            Text(
                labels.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .semantics { heading() },
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(labels.placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = labels.clear)
                        }
                    }
                },
                singleLine = true,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .focusRequester(focusRequester),
            )
            Spacer(Modifier.height(8.dp))

            val hasHiddenInResults = matchingBlocks.any { !it.onScreen }
            val nothingFound = trimmed.isNotEmpty() && matchingBlocks.isEmpty() && settingRows.isEmpty()

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                if (nothingFound) {
                    item(key = "empty") {
                        Text(
                            String.format(labels.emptyFormat, trimmed),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 20.dp),
                        )
                    }
                }

                if (matchingBlocks.isNotEmpty()) {
                    item(key = "blocks_header") {
                        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp)) {
                            Text(
                                if (trimmed.isEmpty()) labels.groupHidden else labels.groupBlocks,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.semantics { heading() },
                            )
                            if (hasHiddenInResults) {
                                Text(
                                    labels.hiddenHint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                    }
                    items(matchingBlocks, key = { "block:${it.item.id}" }) { row ->
                        val shape = MaterialTheme.shapes.medium
                        Surface(
                            shape = shape,
                            color = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(shape)
                                .combinedClickable(
                                    enabled = row.unavailable == null,
                                    onClick = {
                                        if (row.onScreen || row.item.isTile) {
                                            onDismiss()
                                            onOpenItem(row.item)
                                        } else {
                                            onAddAndEdit(row.item)
                                        }
                                    },
                                    onLongClick = if (!row.onScreen) {
                                        {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onAddAndEdit(row.item)
                                        }
                                    } else {
                                        null
                                    },
                                ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        row.icon,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        row.title,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        row.unavailable ?: row.desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                if (!row.onScreen) {
                                    FilledTonalButton(
                                        onClick = { onAddAndEdit(row.item) },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier.heightIn(min = 34.dp),
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(labels.add, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                    }
                                } else if (row.unavailable == null) {
                                    Text(
                                        labels.onScreen,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                if (settingRows.isNotEmpty()) {
                    item(key = "settings_header") {
                        Text(
                            labels.groupSettings,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(
                                    start = 12.dp,
                                    end = 12.dp,
                                    top = if (matchingBlocks.isNotEmpty()) 14.dp else 8.dp,
                                    bottom = 4.dp,
                                )
                                .semantics { heading() },
                        )
                    }
                    items(settingRows, key = { "setting:${it.id}" }) { row ->
                        Surface(
                            onClick = {
                                pendingRowId = row.id
                                settingsSearch.open(row.id)
                            },
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp, horizontal = 4.dp),
                        ) {
                            ListItem(
                                overlineContent = {
                                    Text(
                                        buildAnnotatedString {
                                            append(highlightMarks(row.trail, row.trailMarks, markStyle))
                                            if (row.matched != null) {
                                                append(" · ")
                                                append(highlightMarks(row.matched, row.matchedMarks, markStyle))
                                            }
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        highlightMarks(row.summary, row.summaryMarks, markStyle),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                leadingContent = {
                                    Icon(
                                        row.icon,
                                        contentDescription = null,
                                        tint = if (row.unavailable) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
                                    )
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            ) {
                                Text(
                                    highlightMarks(row.title, row.titleMarks, markStyle),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun highlightMarks(text: String, marks: List<IntRange>, style: SpanStyle): AnnotatedString = buildAnnotatedString {
    append(text)
    for (range in marks) {
        addStyle(style, range.first.coerceIn(0, text.length), (range.last + 1).coerceIn(0, text.length))
    }
}
