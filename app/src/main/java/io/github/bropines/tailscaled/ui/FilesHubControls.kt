package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** The top-level chooser tracks the pager even when a swipe is cancelled. */
@Composable
internal fun FilesHubTabs(
    selected: Int,
    position: () -> Float,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val labels = listOf("TailDrive", "Taildrop", "TailShare")
    val icons = listOf(Icons.Default.FolderShared, Icons.AutoMirrored.Filled.Send, Icons.Default.Share)
    BoxWithConstraints(
        modifier.fillMaxWidth().background(colors.surfaceContainer, MaterialTheme.shapes.extraLarge).padding(4.dp)
    ) {
        val cell = maxWidth / labels.size
        val wide = cell >= 138.dp * LocalDensity.current.fontScale
        Box(
            Modifier.matchParentSize()
        ) {
            Box(
                Modifier.width(cell).fillMaxHeight()
                    .offset { IntOffset((cell.toPx() * position().coerceIn(0f, labels.lastIndex.toFloat())).roundToInt(), 0) }
                    .background(colors.primaryContainer, MaterialTheme.shapes.large)
            )
        }
        Row(Modifier.fillMaxWidth().selectableGroup().height(IntrinsicSize.Min)) {
            labels.forEachIndexed { index, title ->
                val active = index == selected
                val source = remember { MutableInteractionSource() }
                val icon: @Composable () -> Unit = {
                    Icon(icons[index], null, Modifier.size(21.dp),
                        tint = if (active) colors.primary else colors.onSurfaceVariant)
                }
                val label: @Composable () -> Unit = {
                    Text(title, style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .tvFocusRing(source, MaterialTheme.shapes.large)
                        .clip(MaterialTheme.shapes.large)
                        .selectable(active, interactionSource = source, indication = ripple(), role = Role.Tab) { onSelect(index) }
                        .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (wide) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        icon()
                        label()
                    } else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        icon()
                        label()
                    }
                }
            }
        }
    }
}

/** Actions sit outside the scrolling content, within the hub's existing system-bar insets. */
@Composable
internal fun FilesActionBar(content: @Composable RowScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(
            Modifier.readableWidth().fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
internal fun RowScope.FilesAction(
    label: String,
    icon: ImageVector,
    secondary: Boolean = false,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
            .tvFocusRing(source, MaterialTheme.shapes.large),
        interactionSource = source,
        shape = MaterialTheme.shapes.large,
        colors = if (secondary) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.buttonColors(),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
    ) {
        Icon(icon, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, textAlign = TextAlign.Center)
    }
}
