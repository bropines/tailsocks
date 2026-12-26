package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material3.IconButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.zIndex
import io.github.bropines.tailscaled.core.DashboardPlacement
import kotlin.math.abs
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.Feature
import io.github.bropines.tailscaled.models.PeerData
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

/*
 * The home screen of a window that is not a phone. MainScreen decides which windows those
 * are — a phone, upright or turned, and a foldable keep the layouts they had — and lays the
 * dashboard out with the two pieces in this file: columns that end on the window's bottom
 * line, and the card of the tailnet's devices that is what makes the height worth filling.
 */

/**
 * The home screen of a window that is not a phone and has no fold to lay out around: a
 * tablet either way up, a desktop window. [width] and [height] are the space under the top
 * bar; [status] is the status column of the phone layouts and [menu] their grid of
 * destinations, so the dashboard shows the same things and adds what a phone has no room
 * for: the tailnet's devices ([peers], see [DevicesGlance]) and the live state of the
 * service, cards that run to the bottom of the window.
 *
 * Lying on its side (or wide enough either way) the window gets two columns: the status
 * with the live state under it — the service now, and in detail — and the destinations
 * with the devices under them. Upright, the status goes across the top, and under it the
 * menu with the live state beside a column of devices; on a window too narrow for two
 * columns of cards, the menu across and the devices under it.
 *
 * Where the live state is not offered on the home screen (a television: it is diagnostics,
 * and kept in the settings), the status has its column to itself and its card takes the
 * height that is left — [status] is told so, as in a phone's two panes. [menuCount] is how
 * many destinations [menu] draws: a device that is offered fewer gets fewer columns. [wideMenuRows]
 * is how many rows of their own the menu has under its cards (a tile that states its state), each of
 * which the devices give that much of their room to.
 */
@Composable
internal fun MainDashboard(
    window: WindowLayout,
    width: Dp,
    height: Dp,
    status: @Composable ColumnScope.(fillHeight: Boolean, scroll: ScrollState) -> Unit,
    menu: @Composable (columns: Int, cardHeight: Dp, scroll: ScrollState) -> Unit,
    menuCount: Int,
    peers: List<PeerData>?,
    connected: Boolean,
    onOpenPeers: (peerId: String?) -> Unit,
    wideMenuRows: Int = 0,
    editing: Boolean = false,
    editRail: Boolean = false,
    onStartEditing: () -> Unit,
    placement: DashboardPlacement,
    onPlacement: (DashboardPlacement) -> Unit,
) {
    val margin = window.margin
    val inner = width - margin * 2
    val showLive = Feature.LIVE_STATE_ON_HOME.offered()
    val scroll = rememberScrollState()
    // On a window that is not tall, two rows of shorter cards leave the devices more room.
    val cardHeight = if (window.heightClass == WindowHeightClass.EXPANDED) 96.dp else 88.dp
    val pings = rememberGlancePings(peers)
    val nowMillis = rememberGlanceNow(peers)
    val devices: @Composable () -> Unit = {
        DevicesGlance(peers, connected, pings, nowMillis, onOpenPeers)
    }
    val sideBySide = window.widthClass >= WindowWidthClass.EXPANDED || width > height
    val panels = listOf(!placement.swapped, placement.swapped)
    val panelContent: List<@Composable () -> Unit> = panels.mapIndexed { index, isLive ->
        @Composable {
            DashboardPanel(
                onStartEditing = onStartEditing,
                editing = editing, startColumn = index == 0,
                canMoveVertically = sideBySide || index == 0,
                first = placement.first(isLive),
                onSwap = { onPlacement(placement.swap()) },
                onFlip = { onPlacement(placement.flip(isLive)) },
            ) { header, actions ->
                if (isLive) {
                    LiveDiagnosticsCard(fillHeight = true, headerModifier = header, editActions = actions)
                } else {
                    DevicesGlance(peers, connected, pings, nowMillis, onOpenPeers, headerModifier = header, editActions = actions)
                }
            }
        }
    }
    val statusColumn: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { status(false, scroll) }
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = margin)
    ) {
        Spacer(Modifier.height(DASHBOARD_EDGE))
        val minHeight = height - DASHBOARD_EDGE * 2
        when {
            sideBySide -> {
                // The phone-landscape layout's proportion: a share of the width, never more
                // than a column of cards needs.
                val statusWidth = (width * 0.38f).coerceIn(280.dp, 400.dp)
                val menuTop: @Composable () -> Unit = {
                    menu(dashboardMenuColumns(inner - statusWidth - DASHBOARD_GAP, menuCount), cardHeight, scroll)
                }
                if (showLive) {
                    DashboardColumns(
                        minHeight = minHeight,
                        widths = listOf(statusWidth, null),
                        tops = listOf(statusColumn, menuTop),
                        fills = panelContent,
                        fillFirst = panels.map { placement.first(it) },
                        columnGap = DASHBOARD_GAP,
                    )
                } else {
                    // The status alone in its column: as tall as the window leaves, or as
                    // its own content when that is more — measured by intrinsics, so the
                    // card that takes the rest is never squeezed out by what is around it.
                    DashboardColumns(
                        minHeight = minHeight,
                        widths = listOf(statusWidth, null),
                        tops = listOf(
                            {
                                Column(
                                    Modifier.fillMaxWidth().heightIn(min = minHeight).height(IntrinsicSize.Min),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) { status(true, scroll) }
                            },
                            menuTop
                        ),
                        fills = listOf({}, devices),
                        columnGap = DASHBOARD_GAP,
                        // A television's window is short: three rows of devices under the
                        // menu, without a page that scrolls by a few dp to show a fourth; a row
                        // the menu has of its own takes the room of one of them.
                        fillMinHeight = 240.dp - WIDE_MENU_ROW * wideMenuRows,
                    )
                }
            }
            // Two columns of cards at least as wide as a phone's: the menu in the phone's two
            // columns, the live state under it, and the devices beside both — the longest list
            // gets the longest column. The menu's gap between the columns, so the devices' edge
            // lines up with the cards'.
            showLive && columnsFor(inner, 320.dp, MENU_GAP, maxColumns = 2) > 1 -> DashboardColumns(
                minHeight = minHeight,
                header = statusColumn,
                widths = listOf(null, null),
                tops = listOf({ menu(2, cardHeight, scroll) }, {}),
                fills = panelContent,
                fillFirst = listOf(placement.first(panels.first()), false),
                columnGap = MENU_GAP,
            )
            else -> DashboardColumns(
                minHeight = minHeight,
                header = statusColumn,
                widths = listOf(null),
                tops = listOf({ menu(menuColumnsFor(inner, menuCount), cardHeight, scroll) }),
                fills = listOf(devices),
            )
        }
        Spacer(Modifier.height(DASHBOARD_EDGE))
        Spacer(Modifier.height(if (editing && !editRail) 136.dp else 0.dp))
    }
}

/** Drag the existing card header. Buttons and scrolling in the body keep their own gestures. */
@Composable
private fun DashboardPanel(
    onStartEditing: () -> Unit,
    editing: Boolean,
    startColumn: Boolean,
    canMoveVertically: Boolean,
    first: Boolean,
    onSwap: () -> Unit,
    onFlip: () -> Unit,
    content: @Composable (Modifier, (@Composable () -> Unit)?) -> Unit,
) {
    if (!editing) {
        // Observe the whole panel, including scrollable content. Replacing this
        // subtree on entry also cancels the pending click of a child under the finger.
        Box(Modifier.fillMaxSize().onLongPressAnywhere(enabled = true, onLongPress = onStartEditing)) {
            content(Modifier, null)
        }
        return
    }
    var drag by remember { mutableStateOf(Offset.Zero) }
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
    val header = Modifier.pointerInput(startColumn, canMoveVertically, first, rtl) {
        val threshold = 40.dp.toPx()
        detectDragGestures(
            onDragCancel = { drag = Offset.Zero },
            onDragEnd = {
                val delta = drag
                drag = Offset.Zero
                if (abs(delta.x) > abs(delta.y)) {
                    if (abs(delta.x) >= threshold && (delta.x > 0) == (startColumn != rtl)) onSwap()
                } else if (canMoveVertically && abs(delta.y) >= threshold && (delta.y > 0) == first) {
                    onFlip()
                }
            },
        ) { change, amount ->
            change.consume()
            drag += amount
        }
    }
    Box(
        Modifier.fillMaxSize().zIndex(if (drag == Offset.Zero) 0f else 1f)
            .graphicsLayer {
                translationX = drag.x
                translationY = drag.y
                alpha = if (drag == Offset.Zero) 1f else .85f
            }
    ) {
        content(header) {
            if (canMoveVertically) {
                IconButton(onClick = onFlip) {
                    Icon(
                        if (first) Icons.Default.ArrowDownward else Icons.Default.ArrowUpward,
                        stringResource(if (first) R.string.dashboard_below else R.string.dashboard_above),
                    )
                }
            }
            IconButton(onClick = onSwap) {
                Icon(Icons.Default.SwapHoriz, stringResource(R.string.dashboard_swap))
            }
        }
    }
}

/**
 * The menu's columns beside the status: [menuColumnsFor]'s two to four, and every one of the
 * [entries] in one row once they fit at its smallest card — a desktop-sized window, where two
 * rows of four would be eight wide slabs.
 */
private fun dashboardMenuColumns(width: Dp, entries: Int): Int =
    if (width + MENU_GAP >= (MENU_MIN_CARD + MENU_GAP) * entries) entries else menuColumnsFor(width, entries)

/** menuColumnsFor's narrowest card. */
private val MENU_MIN_CARD = 100.dp

/** Above and below the dashboard, as the phone layouts leave under the top bar. */
private val DASHBOARD_EDGE = 12.dp

/** Between the status column and the menu, and under the status where it runs across. */
private val DASHBOARD_GAP = 24.dp

/** What a row of its own in the menu costs: the tile (WideMenuCard's 64dp) and the gap above it. */
private val WIDE_MENU_ROW = 80.dp

/** MenuGrid's own gap between two cards. */
private val MENU_GAP = 16.dp

/**
 * What "last seen" on the devices card counts from: the clock at each new list. A demo
 * carries no clock, so there time stands at the newest stamp it holds, as on the Peers
 * screen — a render made next month reads as one made today.
 */
@Composable
private fun rememberGlanceNow(peers: List<PeerData>?): Long {
    val demo = LocalDemo.current
    return remember(peers) {
        if (demo == null) System.currentTimeMillis()
        else peers.orEmpty().mapNotNull { parseRfc3339Millis(it.lastSeen) }.maxOrNull() ?: System.currentTimeMillis()
    }
}

/**
 * The dashboard's columns, side by side under an optional [header] that spans them. Each
 * column holds what it holds at its own height ([tops]) and, under that, one card ([fills])
 * stretched so that every column ends on one line: the bottom of [minHeight] — the window —
 * or lower when a column needs more, and then the page scrolls. A column of banners next to
 * a short menu does not leave a hole under the menu, and neither leaves the bottom of the
 * window empty.
 *
 * [widths] gives each column a width, or null for a share of what the fixed ones leave. A
 * fill card is never made shorter than [fillMinHeight]: squeezed to a strip it would say
 * nothing, and scrolling down to it is better. A fill is laid out at exactly its size, so
 * its root should fill what it is given. A fill that draws nothing leaves its column to end
 * where its top does.
 *
 * Measured in one pass, from the slots' own heights: the preview renderer draws the first
 * frame only, and a layout that settles on the second would never be seen there.
 */
@Composable
internal fun DashboardColumns(
    minHeight: Dp,
    widths: List<Dp?>,
    tops: List<@Composable () -> Unit>,
    fills: List<@Composable () -> Unit>,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit = {},
    headerGap: Dp = DASHBOARD_GAP,
    columnGap: Dp = DASHBOARD_GAP,
    fillGap: Dp = MENU_GAP,
    fillMinHeight: Dp = 280.dp,
    fillFirst: List<Boolean> = List(widths.size) { false },
) {
    require(widths.size == tops.size && tops.size == fills.size) { "a width, a top and a fill per column" }
    Layout(contents = listOf(header) + tops + fills, modifier = modifier) { slots, constraints ->
        val n = widths.size
        val gap = columnGap.roundToPx()
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val fixed = widths.sumOf { it?.roundToPx() ?: 0 }
        val shared = widths.count { it == null }
        val share = if (shared == 0) 0 else ((width - fixed - gap * (n - 1)) / shared).coerceAtLeast(0)
        val columnWidths = widths.map { it?.roundToPx() ?: share }

        val headerPlaceables = slots[0].map { it.measure(Constraints.fixedWidth(width)) }
        val columnsTop = headerPlaceables.sumOf { it.height } + if (headerPlaceables.isEmpty()) 0 else headerGap.roundToPx()
        val topPlaceables = List(n) { i -> slots[1 + i].map { it.measure(Constraints.fixedWidth(columnWidths[i])) } }
        val topBottoms = List(n) { i -> columnsTop + topPlaceables[i].sumOf { it.height } }
        val fillOffsets = List(n) { i ->
            topBottoms[i] + if (topPlaceables[i].isEmpty()) 0 else fillGap.roundToPx()
        }
        val bottom = maxOf(
            minHeight.roundToPx().coerceAtLeast(constraints.minHeight),
            (0 until n).maxOf { i ->
                if (slots[1 + n + i].isEmpty()) topBottoms[i] else fillOffsets[i] + fillMinHeight.roundToPx()
            },
        )
        val fillPlaceables = List(n) { i ->
            slots[1 + n + i].map { it.measure(Constraints.fixed(columnWidths[i], (bottom - fillOffsets[i]).coerceAtLeast(0))) }
        }
        layout(width, bottom) {
            var y = 0
            headerPlaceables.forEach { it.placeRelative(0, y); y += it.height }
            var x = 0
            for (i in 0 until n) {
                val before = fillFirst[i] && fillPlaceables[i].isNotEmpty()
                y = if (before) bottom - topPlaceables[i].sumOf { it.height } else columnsTop
                topPlaceables[i].forEach { it.placeRelative(x, y); y += it.height }
                fillPlaceables[i].forEach { it.placeRelative(x, if (before) columnsTop else fillOffsets[i]) }
                x += columnWidths[i] + gap
            }
        }
    }
}

/** No screen shows more rows than this; past it the card is a list nobody reads at a glance. */
private const val GLANCE_MAX_ROWS = 24

/** A row narrower than this cuts the name short; past two of these, the rows stand in columns. */
private val GLANCE_MIN_CELL = 300.dp

/**
 * The tailnet at a glance, on a large window's dashboard: the other devices, online ones
 * first as on the Peers screen, each with its address, how it is reached and its latency,
 * the exit node in use marked. As many as the card has room for, and the way to all of them.
 *
 * [peers] null is nothing to list yet: [connected] tells "still coming up" from "not
 * running". [pings] holds the daemon's raw answers by address, as the Peers screen keeps
 * them; [nowMillis] is what "last seen" counts from.
 */
@Composable
internal fun DevicesGlance(
    peers: List<PeerData>?,
    connected: Boolean,
    pings: Map<String, String>,
    nowMillis: Long,
    /** Null for the list as a whole, a node's id for its details. */
    onOpenPeers: (peerId: String?) -> Unit,
    modifier: Modifier = Modifier,
    headerModifier: Modifier = Modifier,
    editActions: (@Composable () -> Unit)? = null,
) {
    // The live state card's look: the two stand side by side on the dashboard.
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
        modifier = modifier.fillMaxSize()
    ) {
        Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
            Row(modifier = headerModifier, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.peers_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    if (peers.isNullOrEmpty()) ""
                    else stringResource(R.string.summary_online, peers.count { it.online == true }, peers.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                editActions?.invoke()
                TextButton(onClick = { onOpenPeers(null) }) {
                    Text(stringResource(R.string.tablet_main_peers_all), maxLines = 1)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }
            val body = Modifier.fillMaxWidth().weight(1f)
            when {
                peers == null -> GlanceMessage(
                    stringResource(if (connected) R.string.tablet_main_peers_waiting else R.string.tablet_main_peers_offline),
                    body
                )
                peers.isEmpty() -> GlanceMessage(stringResource(R.string.tablet_main_peers_none), body)
                else -> {
                    val selectedLabel = stringResource(R.string.peer_exit_node_selected)
                    val offeredLabel = stringResource(R.string.peer_exit_node_offered)
                    // The Peers screen's reading of each path, with the same names.
                    val pathNames = rememberPeerPathNames(peers)
                    val pathWords = peerPathWords()
                    FittingGrid(modifier = body.padding(end = 12.dp, top = 4.dp)) {
                        peers.take(GLANCE_MAX_ROWS).forEach { peer ->
                            GlanceRow(
                                peer = peer,
                                ping = pingStateOf(pings[peer.getPrimaryIp()]),
                                nowMillis = nowMillis,
                                pathNames = pathNames,
                                pathWords = pathWords,
                                selectedLabel = selectedLabel,
                                offeredLabel = offeredLabel,
                                onClick = { onOpenPeers(peer.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The card with no rows: the app's empty state, in the middle of the space they would take. */
@Composable
private fun GlanceMessage(text: String, modifier: Modifier) {
    EmptyState(icon = Icons.Default.Devices, text = text, modifier = modifier.padding(end = 12.dp))
}

/**
 * Rows in as many columns as [GLANCE_MIN_CELL] allows, in reading order, and only the ones
 * that fit the height whole: a row cut in half at the bottom of the card would look like a
 * list to scroll, and this is not one — the Peers screen is. Unbounded, everything is placed.
 */
@Composable
private fun FittingGrid(
    modifier: Modifier = Modifier,
    columnGap: Dp = 16.dp,
    rowGap: Dp = 4.dp,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val hGap = columnGap.roundToPx()
        val vGap = rowGap.roundToPx()
        val width = constraints.maxWidth
        val columns = columnsFor(width.toDp(), GLANCE_MIN_CELL, columnGap, maxColumns = 3)
        val cell = ((width - hGap * (columns - 1)) / columns).coerceAtLeast(0)
        val placed = mutableListOf<Triple<Placeable, Int, Int>>()
        var y = 0
        for (row in measurables.chunked(columns)) {
            val cells = row.map { it.measure(Constraints.fixedWidth(cell)) }
            val height = cells.maxOf { it.height }
            if (constraints.hasBoundedHeight && y + height > constraints.maxHeight) break
            cells.forEachIndexed { i, p -> placed += Triple(p, i * (cell + hGap), y) }
            y += height + vGap
        }
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else (y - vGap).coerceAtLeast(0)
        layout(width, height) { placed.forEach { (p, x, top) -> p.placeRelative(x, top) } }
    }
}

/**
 * One device: its OS, its name, and under it the address with how it is reached now — the
 * icon and the words of the Peers list, the endpoint, relay node or city when the cell has
 * the width — and the last round trip; or, offline, how long ago it was seen. The online dot
 * repeats in colour what the second line says in words.
 */
@Composable
private fun GlanceRow(
    peer: PeerData,
    ping: PeerPingState,
    nowMillis: Long,
    pathNames: PeerPathNames,
    pathWords: PeerPathWords,
    selectedLabel: String,
    offeredLabel: String,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val online = peer.online == true
    val ip = peer.getPrimaryIp()
    val path = remember(peer, pathNames, ping) { pathNames.pathOf(peer, isSelf = false, ping = ping) }
    val ago = remember(path, nowMillis, context) {
        (path as? PeerPath.Offline)?.lastSeenMillis?.let { agoText(context, it, nowMillis) }
    }
    val spokenPath = pathWords.spoken(path, ago)
    // A figure measured before the device went away is not its latency now.
    val latency = if (online) (ping as? PeerPingState.Measured)?.latency else null
    val stateWord = stringResource(if (online) R.string.peer_status_online else R.string.peer_status_offline)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = listOfNotNull(stateWord, spokenPath, latency).joinToString(", ") }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PeerOsIcon(
            peer,
            size = 36.dp,
            iconSize = 18.dp,
            // The glance card's colour (surfaceVariant at 35 %) over the screen.
            ring = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f).compositeOver(MaterialTheme.colorScheme.surface)
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                peer.getDisplayName(),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            // The latency stands outside the part that is cut short, as on the Peers screen:
            // a narrow row loses the path before the figure.
            Row {
                // The long line where the cell has the width, the short one where it has not.
                FirstThatFits(Modifier.weight(1f, fill = false).clearAndSetSemantics { contentDescription = ip }) {
                    for (line in pathWords.lines(path, ago).ifEmpty { listOf(null) }) {
                        val (text, inline) = peerPathText(ip, line, path.routeColor(MaterialTheme.colorScheme) ?: muted)
                        Text(
                            text,
                            inlineContent = inline,
                            style = MaterialTheme.typography.bodySmall,
                            color = muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (latency != null) {
                    Text(
                        buildAnnotatedString {
                            append(" · ")
                            withStyle(SpanStyle(color = accent, fontWeight = FontWeight.Medium)) { append(latency) }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
        ExitNodeBadge(
            peer = peer,
            selectedLabel = selectedLabel,
            offeredLabel = offeredLabel,
            modifier = Modifier.padding(start = 8.dp)
        )
        if (online) {
            Box(Modifier.padding(start = 10.dp).size(8.dp).clip(CircleShape).background(PEER_ONLINE_GREEN))
        } else {
            Spacer(Modifier.width(18.dp))
        }
    }
}

/**
 * Round trips to the online devices the card lists, measured when it first shows them and
 * again every minute while the screen is in front; a new figure replaces the old one only
 * when it lands, so the rows never blink empty. Nothing is measured in a preview, which
 * carries its figures in [LocalDemo] — and nothing at all on a phone, which has no card.
 */
@Composable
internal fun rememberGlancePings(peers: List<PeerData>?): Map<String, String> {
    val demo = LocalDemo.current
    val pings = remember { mutableStateMapOf<String, String>().apply { demo?.pings?.let { putAll(it) } } }
    if (demo != null || LocalInspectionMode.current) return pings
    val ips = remember(peers) {
        peers.orEmpty().filter { it.online == true }.take(GLANCE_MAX_ROWS).map { it.getPrimaryIp() }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(ips, lifecycle) {
        if (ips.isEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                // A few at a time, as the Peers screen's "Ping all" does: forty disco pings at
                // once would queue in the daemon and time out there, not on the network.
                for (batch in ips.chunked(4)) {
                    coroutineScope { batch.map { ip -> async { pings[ip] = pingPeer(ip) } }.awaitAll() }
                }
                delay(GLANCE_PING_EVERY_MS)
            }
        }
    }
    return pings
}

private const val GLANCE_PING_EVERY_MS = 60_000L
