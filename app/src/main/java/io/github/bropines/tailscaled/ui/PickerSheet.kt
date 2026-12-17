package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * One row of a [PickerSheet]. Its words arrive already resolved: the sheet is a
 * window of its own and would look them up in the system language — see
 * wrapContextWithLocale().
 */
data class PickerOption<T>(
    val value: T,
    val label: String,
    val icon: ImageVector? = null,
    /** A second line, for when the label alone does not tell the rows apart. */
    val supporting: String? = null,
    /** This one label is machine text — an address, a command — in a list that is not all
     *  machine text; the sheet's own `monospace` sets the face for every row at once. */
    val monospace: Boolean = false,
    val trailing: ImageVector? = null,
)

/**
 * A choice among a handful of options, as a bottom sheet — the shape of the
 * account switcher and the exit-node picker on the main screen, for every
 * smaller picker elsewhere. These used to be dropdown menus: they opened
 * wherever their anchor sat (under the thumb, or clipped at a tablet's edge),
 * gave each option one cramped line and did not mark the current value.
 *
 * With [selected] set the rows are a radio group and the current one carries a
 * check; left null (a command history, say) they are plain actions. A pick is
 * applied at once, so the caller's state has changed by the time the sheet has
 * slid away, and [onDismiss] follows when it is gone — the one place a caller
 * clears its "open" flag, for a pick and a swipe alike.
 *
 * No minimum height, unlike the exit-node picker: that one fills in after it
 * opens and was held at its final height so it would not jump, whereas every
 * list here is known before the sheet appears.
 *
 * [labelMaxLines] overrides how many lines a label may take — one for a
 * command, two for words. A picker whose label is the very text the pick puts
 * somewhere (the peer's "Copy as…") passes Int.MAX_VALUE: that text is never cut.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> PickerSheet(
    title: String,
    options: List<PickerOption<T>>,
    onPick: (T) -> Unit,
    onDismiss: () -> Unit,
    selected: T? = null,
    monospace: Boolean = false,
    labelMaxLines: Int? = null,
) {
    // Opened half height, a sheet settles to its content a frame later and
    // reads as a jump.
    val sheetState = rememberFullSheetState()
    val scope = rememberCoroutineScope()
    AppModalSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        PickerSheetContent(title, options, selected, monospace, labelMaxLines) { value ->
            onPick(value)
            scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
        }
    }
}

/**
 * What a [PickerSheet] holds, without the sheet. Apart so that a preview can
 * draw it: the renderer has no windows, and a sheet is one.
 */
@Composable
internal fun <T> PickerSheetContent(
    title: String,
    options: List<PickerOption<T>>,
    selected: T?,
    monospace: Boolean,
    labelMaxLines: Int? = null,
    onRowClick: (T) -> Unit
) {
    // Past this the list scrolls under a title that stays put; a dozen rows
    // reach it in landscape.
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp
    val choosesOne = selected != null
    // Where a remote starts: on the current choice, or on the first row when there is none.
    val startsAt = options.firstOrNull { it.value == selected } ?: options.firstOrNull()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .navigationBarsPadding()
            .padding(bottom = 16.dp)
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)
        )
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .weight(1f, fill = false)
                .then(if (choosesOne) Modifier.selectableGroup() else Modifier),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Keyed by value, uniquely even if two options share one (LazyKeys.kt).
            val optionKeys = uniqueKeys(options) { "opt:${it.value}" }
            itemsIndexed(options, key = { i, _ -> optionKeys[i] }) { _, option ->
                PickerRow(
                    option = option,
                    isSelected = choosesOne && option.value == selected,
                    choosesOne = choosesOne,
                    monospace = monospace,
                    labelMaxLines = labelMaxLines,
                    modifier = if (option === startsAt) Modifier.tvInitialFocus() else Modifier
                ) { onRowClick(option.value) }
            }
        }
    }
}

@Composable
private fun <T> PickerRow(
    option: PickerOption<T>,
    isSelected: Boolean,
    choosesOne: Boolean,
    monospace: Boolean,
    labelMaxLines: Int?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = MaterialTheme.shapes.medium
    val source = remember { MutableInteractionSource() }
    val indication = LocalIndication.current
    // A radio row says "selected" to TalkBack on its own, so the check needs
    // no words of its own.
    val action = if (choosesOne) {
        Modifier.selectable(selected = isSelected, interactionSource = source, indication = indication, role = Role.RadioButton, onClick = onClick)
    } else {
        Modifier.clickable(interactionSource = source, indication = indication, role = Role.Button, onClick = onClick)
    }
    Surface(
        // Clipped before the click, so the ripple keeps the row's corners; a
        // television's focus ring goes round the clip, or it would lose them.
        modifier = modifier.fillMaxWidth().tvFocusRing(source, shape).clip(shape).then(action),
        shape = shape,
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                else Color.Transparent
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 52.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            option.icon?.let { icon ->
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(
                            if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.primary
                               else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                val machineText = monospace || option.monospace
                Text(
                    option.label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    fontFamily = if (machineText) FontFamily.Monospace else null,
                    // A command is one line, cut at its end; a label may take two.
                    maxLines = labelMaxLines ?: if (machineText) 1 else 2,
                    overflow = TextOverflow.Ellipsis
                )
                // Read in full: it is often the one place a choice is explained.
                option.supporting?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            option.trailing?.let {
                Box(Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = .11f)),
                    contentAlignment = Alignment.Center) {
                    Icon(it, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (isSelected) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
