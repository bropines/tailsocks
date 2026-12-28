package io.github.bropines.tailscaled.ui
import io.github.bropines.tailscaled.core.TaildropOutbox
import io.github.bropines.tailscaled.R

import io.github.bropines.tailscaled.admin.*
import io.github.bropines.tailscaled.core.*
import io.github.bropines.tailscaled.models.*

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.compose.animation.core.animate
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import android.os.SystemClock
import io.github.bropines.tailscaled.ui.theme.TailSocksTheme
import io.github.bropines.tailscaled.core.AppJson
import kotlinx.serialization.decodeFromString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

import androidx.compose.material.icons.filled.Search

class PeersActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapContextWithLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val peerId = intent.getStringExtra(EXTRA_PEER_ID)
        setContent { TailSocksTheme { PeersScreen(onBack = { finish() }, initialPeerId = peerId) } }
    }

    companion object {
        /** A node's id: the screen opens on its details (the home dashboard's device rows). */
        const val EXTRA_PEER_ID = "peer_id"
    }
}

/**
 * The tailnet's devices. [initialQuery] opens the screen with the search out and filled in;
 * [initialTab] opens it on a tab, where the user's last choice would otherwise decide;
 * [initialPeerId] opens it on that node's details.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeersScreen(onBack: () -> Unit, initialQuery: String = "", initialTab: PeerTab? = null, initialPeerId: String? = null) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    // In a preview the list comes from LocalDemo, parsed here and now: nothing
    // started from LaunchedEffect would land before the picture is taken.
    val demo = LocalDemo.current
    // The preview renderer has no daemon and no native bridge; there the demo, or its
    // absence, decides whether the service counts as running.
    val inPreview = LocalInspectionMode.current
    // A television: no search to reveal (typing is the thing it is worst at), no clipboard to
    // copy into — the values are shown instead — and no pager to swipe: the tab chips choose.
    val tv = isTv
    val searchAllowed = Feature.SEARCH.offered()
    val clipboardOffered = Feature.CLIPBOARD_ACTIONS.offered()
    /** Where the remote starts: on the first row, once. */
    val initialFocusSpent = remember { mutableStateOf(false) }
    val demoStatus = remember(demo) {
        demo?.statusJson?.let { runCatching { AppJson.decodeFromString<StatusResponse>(it) }.getOrNull() }
    }
    var isRefreshing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    // Set by a load that found the service down; the screen offers to start it then.
    var daemonStopped by remember { mutableStateOf(inPreview && demo?.running != true) }
    // Whether a load has come back at all, so an empty list before the first answer is
    // not announced as an empty tailnet.
    var loaded by remember { mutableStateOf(demoStatus != null) }
    var selfPeer by remember { mutableStateOf<PeerData?>(demoStatus?.self) }
    var peersList by remember { mutableStateOf(demoStatus?.let(::listablePeers) ?: emptyList()) }
    var peersAccount by remember { mutableStateOf<String?>(null) }
    // Saveable, with the tab and the field's place: a rotation keeps what is being looked for.
    // A query nobody can see or clear would only hide rows, so a television starts without one.
    var searchQuery by rememberSaveable { mutableStateOf(if (searchAllowed) initialQuery else "") }
    var selectedPeer by remember {
        mutableStateOf(initialPeerId?.let { id -> (listOfNotNull(selfPeer) + peersList).firstOrNull { it.id == id } })
    }
    // The peer asked for by node id before the list was there: the screen opens, then the daemon
    // answers, and only then is there a peer to select. Without this the pane fell back to its
    // first row, which is this device.
    var awaitedPeerId by remember { mutableStateOf(initialPeerId.takeIf { selectedPeer == null }) }
    LaunchedEffect(loaded) {
        val id = awaitedPeerId ?: return@LaunchedEffect
        if (!loaded) return@LaunchedEffect
        // One chance: the first list. A refresh a minute later does not move the choice.
        awaitedPeerId = null
        (listOfNotNull(selfPeer) + peersList).firstOrNull { it.id == id }?.let { selectedPeer = it }
    }
    var chooseFor by remember { mutableStateOf<PeerData?>(null) }
    var peerForFileDrop by remember { mutableStateOf<PeerData?>(null) }
    // The peer whose "Copy as…" is open — from a long press on its row, or from the details
    // sheet's button, over that sheet. Its forms are built when it opens, never for the list.
    var copyAsPeer by remember { mutableStateOf<PeerData?>(null) }
    /** Title and text of the QR code on screen, picked from "Copy as…". */
    var peerQr by remember { mutableStateOf<Pair<String, String>?>(null) }
    // Whether the tailnet resolves MagicDNS names, from the same status as the list.
    var magicDns by remember { mutableStateOf(demoStatus?.let(MagicDnsNames::of) ?: MagicDnsNames.UNKNOWN) }
    // The Tailscale version of each node, by node id, as the Admin API reports it — the one
    // property the daemon's status does not carry for a peer. Resolved once per list load,
    // off the main thread, after the list is already on screen; the sheet reads the map and
    // never asks the network itself. Empty until the answer lands, and stays empty when the
    // Admin Console has not been set up: then no peer gets a version row.
    var peerVersions by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val peerPings = remember {
        mutableStateMapOf<String, PeerPingRun>().apply {
            demo?.pings?.forEach { (ip, raw) -> put(ip, PeerPingRun(pingStateOf(raw))) }
        }
    }
    val pingSlots = remember { Semaphore(4) }
    var pingingAll by remember { mutableStateOf(false) }
    var activePingRuns by remember { mutableIntStateOf(0) }
    var pingRefreshRequest by remember { mutableIntStateOf(0) }
    var manualStatusRequest by remember { mutableIntStateOf(0) }

    // Every tab's rows, the search applied within each; the counts on the tabs are their
    // sizes. Worked out once per change of the list or the query, never per page.
    val tabRows = remember(peersList, selfPeer, searchQuery) { peerTabRows(selfPeer, peersList, searchQuery.trim()) }
    // Which tabs there are follows the list alone, so typing never takes away the tab the
    // search runs in — a tab the search empties stays, with its 0.
    val tabs = remember(peersList, selfPeer) { visiblePeerTabs(selfPeer, peersList) }
    var selectedTab by rememberSaveable { mutableStateOf(initialTab ?: storedPeerTab(context)) }
    // A pager per set of tabs, and only a reload changes the set: it opens on the tab in
    // use, or on All when a reload took that tab away. Rebuilt rather than re-aimed, so a
    // page index never briefly means another tab.
    val pager = remember(tabs) { PagerState(currentPage = tabs.indexOf(selectedTab).coerceAtLeast(0)) { tabs.size } }
    LaunchedEffect(pager, loaded) {
        // Before the first load All is the only tab, and the stored one is not gone yet.
        if (loaded && selectedTab !in tabs) selectedTab = PeerTab.ALL
        // Where a swipe or a tap settles: kept for this screen and the next visit. The
        // first value is only where this pager opened, and a fallback to All is not a choice.
        snapshotFlow { pager.settledPage }.drop(1).collect { page ->
            tabs.getOrNull(page)?.let {
                selectedTab = it
                GlobalSettings.setString(context, PEERS_TAB_PREF, it.name)
            }
        }
    }
    // Which tab is on screen. A pager's page, except on a television, which has no pager: the
    // remote's arrows would carry the focus across a page edge, turning the tab under it.
    val currentPage = if (tv) tabs.indexOf(selectedTab).coerceAtLeast(0) else pager.currentPage
    // What is on screen: the details sheet pages through it and "Ping all" pings it.
    val shownRows = tabRows.getValue(tabs.getOrElse(currentPage) { PeerTab.ALL })
    // A scroll position per tab, held out here so a page that leaves the screen, or a pager
    // rebuilt by a reload, comes back where it was.
    val listStates = PeerTab.entries.associateWith { rememberLazyListState() }

    // The search field, folded away until a pull at the top of the list or the top bar's
    // button brings it out; out from the start when the screen opens on a query.
    val searchShown = rememberSaveable { mutableFloatStateOf(if (searchAllowed && initialQuery.isNotEmpty()) 1f else 0f) }
    val searchSlotPx = with(LocalDensity.current) { SEARCH_SLOT_HEIGHT.toPx() }
    val reveal = remember { SearchReveal(searchShown, coroutineScope, searchSlotPx) { searchQuery.isNotEmpty() } }
    val searchOut by remember { derivedStateOf { reveal.fraction > 0f } }
    val searchFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    // Set by the top bar's button: the field takes the keyboard once it is there to take it.
    var focusSearchOnOpen by remember { mutableStateOf(false) }
    // Text typed into a field let go of half-way opens it the rest of the way.
    val searchPinned = searchQuery.isNotEmpty()
    LaunchedEffect(searchPinned) { if (searchPinned && reveal.fraction < 1f) reveal.animateTo(1f) }

    // The system's picker, or the app's own browser on a device without one (TaildropPickers).
    val filePicker = rememberSendFilePicker(multiple = false) { uris ->
        val uri: Uri? = uris.firstOrNull()
        if (uri != null && peerForFileDrop != null) { sendFileToPeer(context, uri, peerForFileDrop!!) }
        peerForFileDrop = null
    }

    fun applyPeerStatus(accountId: String, status: StatusResponse, listedPeers: List<PeerData>) {
        if (peersAccount != accountId) peerVersions = emptyMap()
        peersAccount = accountId
        selfPeer = status.self
        peersList = listedPeers
        magicDns = MagicDnsNames.of(status)
    }

    fun loadPeers() {
        if (isRefreshing) return
        manualStatusRequest++
        val accountId = AccountManager.activeId(context)
        isRefreshing = true
        errorMsg = null
        
        coroutineScope.launch(Dispatchers.IO) {
            try {
                suspend fun showStopped() = withContext(Dispatchers.Main) {
                    daemonStopped = true
                    loaded = true
                    isRefreshing = false
                }
                // A stopped service is not an error to print: the screen offers to start it.
                if (!ProxyState.isActualRunning(context)) {
                    showStopped()
                    return@launch
                }
                // A daemon that is starting answers {"Error": …} for its first seconds — no
                // socket yet, or in Root Mode a bridge not attached yet. Those seconds are the
                // loading state (the refresh spinner over a list that is not there yet), not an
                // error: the read is tried again until the grace runs out. Only a failure that
                // outlasts it is printed; a service stopped meanwhile gets the start offer.
                var read = DaemonStatus.read()
                val graceEnds = SystemClock.elapsedRealtime() + STATUS_GRACE_MS
                while (read is DaemonStatus.Read.Failed && SystemClock.elapsedRealtime() < graceEnds) {
                    delay(STATUS_RETRY_MS)
                    if (!ProxyState.isActualRunning(context)) {
                        showStopped()
                        return@launch
                    }
                    read = DaemonStatus.read()
                }
                val status = when (read) {
                    is DaemonStatus.Read.Ok -> read.status
                    is DaemonStatus.Read.Failed -> throw Exception(context.getString(R.string.peers_status_failed, read.error))
                }
                val loadedPeers = listablePeers(status)
                val accepted = withContext(Dispatchers.Main) {
                    isRefreshing = false
                    if (AccountManager.activeId(context) != accountId) {
                        loadPeers()
                        return@withContext false
                    }
                    applyPeerStatus(accountId, status, loadedPeers)
                    daemonStopped = false
                    loaded = true
                    true
                }
                if (!accepted) return@launch
                // After the list is up, not before: the first answer is an Admin API round
                // trip (or nothing at all, when no token is configured), and the list must
                // not wait on it. One call for the whole list — the source reads its settings
                // once, fetches the device list once and answers every node from memory — so a
                // refresh a minute later costs no network at all.
                val versions = PeerVersionSource.versionsFor(context, listOfNotNull(status.self) + loadedPeers)
                withContext(Dispatchers.Main) {
                    if (peersAccount == accountId) peerVersions = versions
                }
            } catch (e: CancellationException) {
                // The screen left during the wait above: nothing to show, and nobody to show it to.
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isRefreshing = false
                    daemonStopped = false
                    loaded = true
                    errorMsg = e.message ?: context.getString(R.string.peers_network_error)
                }
            }
        }
    }

    fun onPingActivityChanged(active: Boolean) {
        if (active) {
            if (activePingRuns++ == 0) pingRefreshRequest++
        } else {
            activePingRuns--
        }
    }

    suspend fun pingRows(addresses: List<String>) {
        val queue = addresses.filter { it.isNotBlank() && peerPings[it]?.completed == null }.distinct()
        if (queue.isEmpty()) return
        // Settings → Appearance → Ping: how many round trips each row measures and how far apart.
        // pingSlots keeps how many are in flight at once, so forty rows do not flood the daemon.
        val count = GlobalSettings.getPingCount(context)
        val interval = GlobalSettings.getPingIntervalMs(context).toLong()
        queue.forEach { peerPings[it] = PeerPingRun(PeerPingState.InFlight, completed = 0) }
        onPingActivityChanged(true)
        try {
            coroutineScope {
                queue.map { address ->
                    async {
                        try {
                            measurePeerPingSeries(count = count, intervalMillis = interval, measure = {
                                pingSlots.withPermit { pingStateOf(pingPeer(address)) }
                            }) { count, sample ->
                                peerPings[address] = PeerPingRun(sample, completed = count)
                            }
                        } finally {
                            val last = peerPings.getValue(address).latest
                            peerPings[address] = PeerPingRun(if (last == PeerPingState.InFlight) PeerPingState.Idle else last)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            onPingActivityChanged(false)
        }
    }

    LaunchedEffect(Unit) { if (demo == null && !inPreview) loadPeers() }
    LaunchedEffect(pingRefreshRequest) {
        if (pingRefreshRequest == 0 || demo != null || inPreview) return@LaunchedEffect
        refreshPeerPathsDuringPing(isPinging = { activePingRuns > 0 }) {
            if (isRefreshing || daemonStopped) return@refreshPeerPathsDuringPing
            val request = manualStatusRequest
            val accountId = AccountManager.activeId(context)
            val snapshot = withContext(Dispatchers.IO) {
                DaemonStatus.readOrNull()?.let { it to listablePeers(it) }
            }
            // A manual refresh takes precedence over a status read that was already in flight.
            if (snapshot != null && request == manualStatusRequest && AccountManager.activeId(context) == accountId) {
                applyPeerStatus(accountId, snapshot.first, snapshot.second)
            }
        }
    }

    // What a swipe on a peer's row does (Settings → Gestures), read once per visit to the list.
    val peerSwipes = remember(context) { Gestures.peerToEnd(context) to Gestures.peerToStart(context) }
    val taildropReasons = remember(context) { TaildropReasonStrings.from(context) }
    fun canShare(p: PeerData) = !p.id.isNullOrBlank() && p.id != selfPeer?.id
    fun selectMethod(p: PeerData, method: FileSendMethod = FileSendMethod.read(context)) {
        val blocked = taildropStatusOf(p, taildropReasons) is TaildropStatus.Blocked
        val route = if (canShare(p)) method.resolve(hasFiles = true, dropBlocked = blocked) else FileSendMethod.DROP
        when (route) {
            FileSendMethod.ASK -> chooseFor = p
            FileSendMethod.SHARE -> context.startActivity(
                Intent(context, TailShareActivity::class.java).putExtra(EXTRA_PEER, p.id)
            )
            FileSendMethod.DROP -> if (!blocked) {
                peerForFileDrop = p
                filePicker.pick(to = p.getDisplayName())
            }
        }
    }
    val swipeSendFile = stringResource(R.string.gesture_peer_send_file)
    val swipePing = stringResource(R.string.gesture_peer_ping)
    val swipeCopyIp = stringResource(R.string.gesture_peer_copy_ip)
    val swipeExitNode = stringResource(R.string.gesture_peer_exit_node)
    val swipeDetails = stringResource(R.string.gesture_peer_details)
    val swipeCopyName = stringResource(R.string.gesture_peer_copy_name)
    val swipeCopyAs = stringResource(R.string.gesture_peer_copy_as)
    val swipeOpenWeb = stringResource(R.string.gesture_peer_open_web)

    /**
     * One direction of [p]'s row: the same thing the details sheet, the long press or "Ping all"
     * does for it. Null where it cannot apply to this peer, so the row does not offer it.
     */
    fun peerSwipe(kind: PeerSwipe, p: PeerData): SwipeAction? = when (kind) {
        PeerSwipe.NONE -> null
        PeerSwipe.SEND_FILE -> if (!canShare(p) && taildropStatusOf(p, taildropReasons) is TaildropStatus.Blocked) null
            else SwipeAction(swipeSendFile, Icons.Default.UploadFile) { selectMethod(p) }
        // As "Ping all" does it: offline peers are skipped, the figure lands in the row.
        PeerSwipe.PING -> if (p.online != true) null
            else SwipeAction(swipePing, Icons.Default.NetworkPing) {
                coroutineScope.launch {
                    pingRows(listOf(p.getPrimaryIp()))
                }
            }
        PeerSwipe.COPY_IP -> p.tailscaleIPs?.firstOrNull()?.takeIf { clipboardOffered }?.let { ip ->
            SwipeAction(swipeCopyIp, Icons.Default.ContentCopy) {
                copyToClipboard(context, p.getDisplayName(), ip, context.getString(R.string.copied_to_clipboard, ip))
            }
        }
        // Only a peer that offers exit routes and is not already the one; the exit-node
        // picker's apply, then a reload so the row's badge moves.
        PeerSwipe.EXIT_NODE -> {
            val id = p.id
            val ip = p.tailscaleIPs?.firstOrNull()
            // Capture the owner with this row. An account switch can precede its next refresh.
            val accountId = peersAccount
            if (accountId == null || p.exitNodeOption != true || p.exitNode == true || id.isNullOrEmpty() || ip == null) null
            else SwipeAction(swipeExitNode, Icons.Default.VpnKey) {
                if (accountId != AccountManager.activeId(context)) {
                    loadPeers()
                    return@SwipeAction
                }
                coroutineScope.launch(Dispatchers.IO) {
                    val result = ExitNodeApply.select(context, id, ip, accountId = accountId)
                    withContext(Dispatchers.Main) {
                        if (result is ExitNodeApply.Result.Refused) {
                            Toast.makeText(context, context.getString(R.string.settings_local_api_error_format, result.message), Toast.LENGTH_SHORT).show()
                        }
                        loadPeers()
                    }
                }
            }
        }
        PeerSwipe.DETAILS -> SwipeAction(swipeDetails, Icons.Default.Info) { selectedPeer = p }
        // The MagicDNS name without its root dot, or the name the list shows when there is none.
        PeerSwipe.COPY_NAME -> if (!clipboardOffered) null else {
            val name = p.dnsName?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: p.getDisplayName()
            SwipeAction(swipeCopyName, Icons.Default.Badge) {
                copyToClipboard(context, p.getDisplayName(), name, context.getString(R.string.copied_to_clipboard, name))
            }
        }
        // The long press's "Copy as…" sheet: names, addresses, ssh and ping commands.
        PeerSwipe.COPY_AS -> if (!clipboardOffered) null
            else SwipeAction(swipeCopyAs, Icons.Default.ContentPaste) { copyAsPeer = p }
        // Whatever the device serves on port 80, in the browser; the tunnel carries it.
        PeerSwipe.OPEN_WEB -> p.tailscaleIPs?.firstOrNull { !it.contains(':') }?.let { ip ->
            SwipeAction(swipeOpenWeb, Icons.Default.OpenInBrowser) {
                if (!context.tryStartActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://$ip/")))) {
                    Toast.makeText(context, context.getString(R.string.cannot_open_browser), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // How each peer is reached, named: which node a peer relay is, which city a DERP region.
    // Fetched beside the list whenever the relays in use change; the rows and the details
    // read them through LocalPeerPathNames.
    val pathNames = rememberPeerPathNames(peersList)
    val pathWords = peerPathWords()

    // What "last seen" is measured against: the clock at each load. A demo carries no clock,
    // so there time stands at the newest stamp it holds — a render made next month reads as
    // one made today.
    val nowMillis = remember(peersList, selfPeer) {
        if (demo == null) System.currentTimeMillis()
        else (listOfNotNull(selfPeer) + peersList).mapNotNull { parseRfc3339Millis(it.lastSeen) }.maxOrNull()
            ?: System.currentTimeMillis()
    }

    // A large window shows the list and the details of a peer side by side, the details in a
    // pane where a phone opens them in a sheet; see ListDetailLayout. Not while the service is
    // stopped or the load failed: there is no list then, and the message takes the width.
    val window = rememberWindowLayout()
    val twoPane = window.listDetail && !daemonStopped && errorMsg == null
    // What the details page through: this tab's rows, under this search.
    val allSelectablePeers = listOfNotNull(shownRows.self) + shownRows.peers
    // The pane's peer: the one picked, while this tab and this search still list it, and the
    // first row otherwise — a pane left empty until something is tapped would be the empty
    // half-window this layout is here to fill. Matched by node id; see pagesAround.
    val panePeer = if (!twoPane) null else selectedPeer
        ?.let { picked -> allSelectablePeers.firstOrNull { if (picked.id != null) it.id == picked.id else it == picked } }
        ?: allSelectablePeers.firstOrNull()

    // The peers around [p] for the details to page through. The list is what they page
    // through, so the list stays here and the details borrow a window onto it: the peer at 0
    // (the refreshed instance, so they stop rendering the snapshot they were opened on), the
    // two that can slide in under the finger, and the two beyond those, which only decide
    // whether the arriving page draws an arrow of its own. Handing over the neighbouring
    // PeerData rather than bare prev/next callbacks is what lets the next peer be drawn while
    // the finger is still down; a callback can only be fired once it is up.
    fun pagesAround(p: PeerData): (Int) -> PeerPage? {
        // By node id, not by the object: PeerData is a data class whose equality covers
        // the traffic counters and the last-seen stamps, so every refresh replaces the
        // selected peer with an equal-looking but unequal instance. indexOf would then
        // return -1, the left arrow would vanish and a swipe right would jump to the top
        // of the list. The same reason self is compared by id below.
        val currentIndex =
            if (p.id != null) allSelectablePeers.indexOfFirst { it.id == p.id }
            else allSelectablePeers.indexOf(p)
        return { offset ->
            // currentIndex is -1 when a refresh or a search has filtered the selected
            // peer out from under the sheet: then it is the only page there is.
            val target =
                if (currentIndex < 0) p.takeIf { offset == 0 }
                else allSelectablePeers.getOrNull(currentIndex + offset)
            target?.let { peer ->
                PeerPage(
                    peer,
                    isSelf = peer.id?.let { it == selfPeer?.id } ?: (peer === selfPeer),
                    version = peer.id?.let { peerVersions[it] }
                )
            }
        }
    }

    // The search field, folded away until a pull at the top of the list or the top bar's
    // button brings it out. Nothing to search while the service is stopped. Out of the
    // composition while folded, so neither a screen reader nor the keyboard finds a field
    // nobody can see; the top bar's button is the way in for both.
    val searchSlot: @Composable () -> Unit = {
        if (searchAllowed && !daemonStopped && searchOut) {
            Box(
                Modifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        // Measured whole, shown as far as it is out: it slides down
                        // from under the top bar with the finger, fading in as it comes.
                        val placeable = measurable.measure(constraints)
                        reveal.heightPx = placeable.height.toFloat()
                        val height = (placeable.height * reveal.fraction).roundToInt()
                        layout(placeable.width, height) {
                            placeable.placeWithLayer(0, height - placeable.height) { alpha = reveal.fraction }
                        }
                    }
            ) {
                CompactSearchBar(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholderText = stringResource(R.string.peers_search_placeholder),
                    modifier = Modifier
                        .readableWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .focusRequester(searchFocus)
                        // A tap on a field let go of half-way opens it the rest of the way.
                        .onFocusChanged { if (it.isFocused) reveal.animateTo(1f) }
                )
            }
            LaunchedEffect(Unit) {
                if (focusSearchOnOpen) {
                    focusSearchOnOpen = false
                    searchFocus.requestFocus()
                }
            }
        }
    }

    // Only when there is a choice: a list that no filter narrows has just All.
    val tabRow: @Composable () -> Unit = {
        if (!daemonStopped && errorMsg == null && tabs.size > 1) {
            ScrollableSlidingSegmentedChips(
                items = tabs.map { SegmentedChipItem(stringResource(it.label), count = tabRows.getValue(it).size) },
                selectedIndex = currentPage,
                onOptionSelected = {
                    if (tv) {
                        tabs.getOrNull(it)?.let { tab ->
                            selectedTab = tab
                            GlobalSettings.setString(context, PEERS_TAB_PREF, tab.name)
                        }
                    } else coroutineScope.launch { pager.animateScrollToPage(it) }
                },
                modifier = Modifier.readableWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                height = 36.dp
            )
        }
    }

    // The rows, a page per tab.
    val peerPages: @Composable () -> Unit = {
        val searching = searchQuery.isNotBlank()
        // Where there is nothing to paste into there is no "Copy as…" to long-press: the
        // details' button shows the forms instead.
        val copyAsLabel = stringResource(R.string.peer_copy_as)
        val rowCopyAs: ((PeerData) -> Unit)? = if (clipboardOffered) { p -> copyAsPeer = p } else null
        // One tab's rows. Beside a pager it is a page; on a television, which has no pager, it is
        // the whole list, rebuilt for the tab the chips chose.
        val tabPage: @Composable (Int) -> Unit = { page ->
            val tab = tabs[page]
            val rows = tabRows.getValue(tab)
            // Two-pane, the row whose details are beside the list is marked.
            val isShown: (PeerData) -> Boolean = { p -> panePeer != null && (if (p.id != null) p.id == panePeer.id else p == panePeer) }
            // Rows keyed by peer, so a refresh that re-sorts or a search that narrows moves rows
            // (with their focus and state) instead of rewriting each with another peer's data.
            // uniqueKeys: a peer without an ID falls back to a composite key, and a repeat
            // cannot crash the list (LazyKeys.kt).
            val peerKeys = remember(rows.peers) { uniqueKeys(rows.peers, ::peerRowKey) }
            LazyColumn(Modifier.fillMaxSize(), state = listStates.getValue(tab), contentPadding = PaddingValues(bottom = 16.dp)) {
                rows.self?.let { self ->
                    item(key = SELF_ROW_KEY) {
                        PeerItem(
                            self,
                            true,
                            peerPings[self.getPrimaryIp()]?.latest ?: PeerPingState.Idle,
                            nowMillis,
                            onLongClick = rowCopyAs?.let { copyAs -> { copyAs(self) } },
                            onLongClickLabel = copyAsLabel.takeIf { rowCopyAs != null },
                            selected = isShown(self),
                            pathWords = pathWords,
                            modifier = Modifier.animateItem().tvFocusOnce(initialFocusSpent)
                        ) { selectedPeer = self }
                    }
                }
                itemsIndexed(rows.peers, key = { index, _ -> peerKeys[index] }) { index, p ->
                    val ping = peerPings[p.getPrimaryIp()]
                    PeerItem(
                        p,
                        false,
                        ping?.latest ?: PeerPingState.Idle,
                        nowMillis,
                        pingProgress = ping?.completed,
                        onLongClick = rowCopyAs?.let { copyAs -> { copyAs(p) } },
                        onLongClickLabel = copyAsLabel.takeIf { rowCopyAs != null },
                        selected = isShown(p),
                        pathWords = pathWords,
                        // The first row, when this device's own is not listed above it. Animated,
                        // so a refresh that re-sorts slides the rows rather than swapping them.
                        modifier = Modifier.animateItem().then(
                            if (index == 0 && rows.self == null) Modifier.tvFocusOnce(initialFocusSpent) else Modifier
                        ),
                        // This device's own row has none: nothing here is done to oneself.
                        swipeToEnd = peerSwipe(peerSwipes.first, p),
                        swipeToStart = peerSwipe(peerSwipes.second, p)
                    ) { selectedPeer = p }
                }
                when {
                    // Nothing in this tab matched, not even this device: say so, and
                    // offer the way back. Without a search no tab is empty — one that
                    // holds nothing is not shown.
                    searching && rows.size == 0 -> item {
                        EmptyState(
                            icon = Icons.Default.SearchOff,
                            text = stringResource(R.string.state_nothing_found),
                            modifier = Modifier.fillParentMaxSize(),
                            actionLabel = stringResource(R.string.state_clear_search),
                            onAction = { searchQuery = "" }
                        )
                    }
                    // Under this device's own row, so it takes a margin, not the page. Only
                    // once this device has an address: before that — logged out, mid-login —
                    // an empty list says nothing about who else is in the tailnet.
                    tab == PeerTab.ALL && !searching && loaded && peersList.isEmpty() &&
                        !selfPeer?.tailscaleIPs.isNullOrEmpty() -> item {
                        EmptyState(
                            icon = Icons.Default.Devices,
                            text = stringResource(R.string.state_peers_alone),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp)
                        )
                    }
                }
            }
        }
        if (tv) {
            tabs.getOrNull(currentPage)?.let { tab -> key(tab) { tabPage(currentPage) } }
        } else key(pager) {
            // A swipe across the list turns the tab, as in Serve & TailCat; the lists only
            // scroll up and down, so the two gestures never compete. The pull that brings
            // out the search reaches the connection from whichever page is under the finger.
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize().nestedScroll(reveal.connection),
                key = { tabs[it] }
            ) { page -> tabPage(page) }
        }
        // A turn in the pane can land on a row scrolled out of sight; the list follows it.
        if (panePeer != null) {
            LaunchedEffect(panePeer.id, currentPage) {
                val index = allSelectablePeers.indexOfFirst { if (panePeer.id != null) it.id == panePeer.id else it == panePeer }
                val state = listStates.getValue(tabs.getOrElse(currentPage) { PeerTab.ALL })
                if (index >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == index && it.offset >= 0 }) {
                    state.animateScrollToItem(index)
                }
            }
        }
    }

    CompositionLocalProvider(LocalPeerPathNames provides pathNames) {
    PredictiveBackContainer(
        onBack = onBack,
        // Back here only closes the Activity, so the container installs no callback and
        // the platform animates across to the real screen underneath.
        popsInAppState = false
    ) {
        Scaffold(
            topBar = {
            Column {
                AppTopBar(
                    title = stringResource(R.string.peers_title),
                    onBack = onBack,
                    actions = {
                        // The search without the pull, for whoever does not know the pull;
                        // and, once it is out, the one tap that empties and folds it.
                        if (!daemonStopped && searchAllowed) {
                            IconButton(onClick = {
                                if (searchOut) {
                                    searchQuery = ""
                                    focusManager.clearFocus()
                                    reveal.animateTo(0f)
                                } else {
                                    focusSearchOnOpen = true
                                    reveal.animateTo(1f)
                                }
                            }) {
                                if (searchOut) Icon(Icons.Default.SearchOff, stringResource(R.string.peers_search_close))
                                else Icon(Icons.Default.Search, stringResource(R.string.peers_search_open))
                            }
                        }
                        val pingingLabel = stringResource(R.string.peer_pinging)
                        IconButton(
                            onClick = {
                                if (pingingAll || isRefreshing) return@IconButton
                                pingingAll = true
                                StatusAsides.bump(context, StatusAsides.PINGS)
                                coroutineScope.launch {
                                    // The rows on screen, this tab's under this search. This
                                    // device is not pinged: a node cannot measure a round trip
                                    // to itself, and the row would only ever show a failure.
                                    try {
                                        pingRows(shownRows.peers.filter { it.online == true }.map { it.getPrimaryIp() })
                                    } finally {
                                        pingingAll = false
                                    }
                                }
                            },
                            // On a television the buttons stay targets while a run is under way (the
                            // click is ignored): one that goes dead takes the remote's focus with it.
                            modifier = Modifier.semantics { if (pingingAll) stateDescription = pingingLabel },
                            enabled = (tv || (!pingingAll && !isRefreshing)) && !daemonStopped &&
                                shownRows.peers.any { it.online == true }
                        ) {
                            if (pingingAll) ButtonBusyIndicator(24.dp)
                            else Icon(Icons.Default.NetworkPing, stringResource(R.string.action_ping_all))
                        }
                        // A pull at the top brings out the search; this button refreshes the list.
                        IconButton(onClick = { loadPeers() }, enabled = !isRefreshing || tv) {
                            if (isRefreshing) ButtonBusyIndicator(24.dp)
                            else Icon(Icons.Default.Refresh, stringResource(R.string.action_refresh))
                        }
                    }
                )
                // Two-pane, the search and the tabs belong to the list and stand over it,
                // not across the window over both panes.
                if (!twoPane) {
                    searchSlot()
                    tabRow()
                }
            }
        }
    ) { padding ->
        if (twoPane) {
            ListDetailLayout(
                window = window,
                twoPane = true,
                modifier = Modifier.padding(padding).fillMaxSize(),
                list = {
                    // Leaving the list for the details and coming back returns to the row.
                    Column(Modifier.fillMaxSize().tvFocusGroup()) {
                        searchSlot()
                        tabRow()
                        Box(Modifier.weight(1f)) { peerPages() }
                    }
                },
                detail = {
                    if (panePeer != null) {
                        PeerDetailsModal(
                            peerAt = pagesAround(panePeer),
                            selfAddress = selfPeer?.tailscaleIPs?.firstOrNull(),
                            onDismiss = { selectedPeer = null },
                            onSendFileClick = { peer -> selectMethod(peer) },
                            onCopyAsClick = { peer -> copyAsPeer = peer },
                            onSelectPeer = { peer -> selectedPeer = peer },
                            onPingActivityChanged = ::onPingActivityChanged
                        )
                    } else {
                        PaneEmptyState(Icons.Default.Devices, stringResource(R.string.tablet_peers_pane_empty))
                    }
                }
            )
        } else {
        // Held to a readable width on a tablet; see ReadableWidth.
        ReadableWidth {
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (daemonStopped) {
                DaemonStoppedState(onStarted = { loadPeers() })
            } else if (errorMsg != null) {
                Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(errorMsg!!, color = MaterialTheme.colorScheme.error, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { loadPeers() }) { Text(stringResource(R.string.action_retry)) }
                }
            } else {
                peerPages()
            }
        }
        }
        }

        // Single-pane, the details are a sheet over the list, as on every phone.
        if (!twoPane) selectedPeer?.let { p ->
            PeerDetailsModal(
                peerAt = pagesAround(p),
                // The near end of every latency the sheet measures. Taken from selfPeer, not
                // from the rows on screen: a tab or a search that hides this device from the
                // list does not change which address the pings leave from.
                // getPrimaryIp() would hand back its "0.0.0.0" sentinel for a Self the
                // daemon has reported without a tailnet address yet — logged out, or
                // mid-login before the node map lands — and the connection block would draw
                // exactly the arrow pointing at nothing it takes a null to avoid.
                selfAddress = selfPeer?.tailscaleIPs?.firstOrNull(),
                onDismiss = { selectedPeer = null },
                onSendFileClick = { peer -> selectMethod(peer) },
                onCopyAsClick = { peer -> copyAsPeer = peer },
                onSelectPeer = { peer -> selectedPeer = peer },
                onPingActivityChanged = ::onPingActivityChanged
            )
        }

        chooseFor?.let { p ->
            val refused = taildropStatusOf(p, taildropReasons) as? TaildropStatus.Blocked
            FileSendChoice(onDismiss = { chooseFor = null }, blocked = refused?.reason) {
                chooseFor = null
                selectMethod(p, it)
            }
        }
        copyAsPeer?.let { p ->
            // Nothing to paste into: the same forms, shown large and with a code, in a dialog.
            if (!clipboardOffered) {
                PeerShowAsDialog(
                    peer = p,
                    isSelf = p.id?.let { it == selfPeer?.id } ?: (p === selfPeer),
                    names = magicDns,
                    onDismiss = { copyAsPeer = null }
                )
                return@let
            }
            val qrLabel = stringResource(R.string.qr_show)
            PeerCopyAsSheet(
                peer = p,
                isSelf = p.id?.let { it == selfPeer?.id } ?: (p === selfPeer),
                names = magicDns,
                onDismiss = { copyAsPeer = null },
                extraOptions = { forms ->
                    // What a camera on another device can use: the first web address the peer
                    // serves, else its name, else its IPv4.
                    val target = forms.firstOrNull { it.kind == PeerCopyKind.WEB }
                        ?: forms.firstOrNull { it.kind == PeerCopyKind.FULL_NAME }
                        ?: forms.firstOrNull { it.kind == PeerCopyKind.IPV4 }
                    listOfNotNull(target?.let {
                        PickerOption<() -> Unit>(
                            value = { peerQr = p.getDisplayName() to it.text },
                            label = qrLabel, icon = Icons.Default.QrCode2, supporting = it.text
                        )
                    })
                }
            )
        }
        peerQr?.let { (title, text) -> QrSheet(title = title, text = text, onDismiss = { peerQr = null }) }
        }
    }
    }
}

// In the background, with its progress in a notification and on the Files page (TaildropOutbox).
private fun sendFileToPeer(context: Context, uri: Uri, peer: PeerData) {
    Toast.makeText(context, context.getString(R.string.taildrop_out_started_format, peer.getDisplayName()), Toast.LENGTH_SHORT).show()
    TaildropOutbox.send(context, listOf(uri), peer, TaildropSource.PEERS)
}

/**
 * The peers worth a row: not this device, not a node with no name at all, not
 * a node shared in from another tailnet, and not Funnel's ingress; online ones
 * first. One function for the live load and for a demo, so the two cannot
 * disagree about what the list contains.
 */
internal fun listablePeers(status: StatusResponse): List<PeerData> {
    val selfId = status.self?.id
    val selfUserId = status.self?.userID
    return status.peers?.values
        ?.filter { it.id != selfId && (!it.hostName.isNullOrBlank() || !it.dnsName.isNullOrBlank()) && it.shareeNode != true && it.hostName != "funnel-ingress-node" }
        // The details sheet's Send file reads this verdict too.
        ?.map { it.withTaildropOwnership(selfUserId) }
        ?.sortedByDescending { it.online == true }
        ?: emptyList()
}

/**
 * The tabs over the peers list. Each is read off the status the list already holds, so a
 * tab costs no request. There is no tab for shared nodes: the netmap's ShareeNode ones —
 * there only because their owner was shared this device — never reach the list, and
 * ipnstate marks nothing as shared in from another tailnet.
 */
enum class PeerTab(@param:StringRes val label: Int) {
    ALL(R.string.peers_tab_all),
    ONLINE(R.string.peers_tab_online),
    OFFLINE(R.string.peers_tab_offline),
    /** Devices of the user this one belongs to. Untagged only: a tagged node belongs to its
     *  tags whoever enrolled it, and its UserID is control's tagged-devices user anyway. */
    MINE(R.string.peers_tab_mine),
    TAGGED(R.string.peers_tab_tagged),
    /** Devices that run TailSocks ([PeerData.isTailSocks]), this one among them. */
    TAILSOCKS(R.string.peer_client_tailsocks),
    /** Peers that offer exit routes, the one in use among them. */
    EXIT_NODES(R.string.peers_tab_exit_nodes);

    /** Whether [peer] belongs in this tab. This device counts as online, as its row draws
     *  it, and is never an exit node for itself. */
    fun matches(peer: PeerData, isSelf: Boolean, ownerId: Long?): Boolean = when (this) {
        ALL -> true
        ONLINE -> isSelf || peer.online == true
        OFFLINE -> !isSelf && peer.online != true
        MINE -> peer.tags.isNullOrEmpty() && ownerId != null && peer.userID == ownerId
        TAGGED -> !peer.tags.isNullOrEmpty()
        TAILSOCKS -> isSelf || peer.isTailSocks
        EXIT_NODES -> !isSelf && peer.exitNodeOption == true
    }
}

/**
 * One tab's rows: this device, while the tab and the search leave it, pinned above the
 * peers. The list and the details sheet's page turn both read this one value — built
 * separately they once disagreed, and a swipe in the sheet landed on a device that was not
 * in the list behind it.
 */
internal class TabRows(val self: PeerData?, val peers: List<PeerData>) {
    val size: Int get() = peers.size + if (self != null) 1 else 0
}

/** Every tab's rows under [query], which is already trimmed; empty is no search. */
internal fun peerTabRows(self: PeerData?, peers: List<PeerData>, query: String): Map<PeerTab, TabRows> {
    val ownerId = self?.userID
    val selfHit = self?.takeIf { it.matchesQuery(query) }
    val hits = if (query.isEmpty()) peers else peers.filter { it.matchesQuery(query) }
    return PeerTab.entries.associateWith { tab ->
        TabRows(
            selfHit?.takeIf { tab.matches(it, isSelf = true, ownerId) },
            hits.filter { tab.matches(it, isSelf = false, ownerId) }
        )
    }
}

/**
 * The tabs worth a place over this list: All, and every filter that narrows it. One that
 * holds nothing would open on an empty page, and one that holds everything would repeat
 * All — Mine in a tailnet of one person's untagged devices, Online when nothing is offline.
 */
internal fun visiblePeerTabs(self: PeerData?, peers: List<PeerData>): List<PeerTab> {
    val total = peers.size + if (self != null) 1 else 0
    val rows = peerTabRows(self, peers, "")
    return PeerTab.entries.filter { it == PeerTab.ALL || rows.getValue(it).size in 1 until total }
}

/** What the search looks at: the name, the address, the OS and the program that names itself. */
private fun PeerData.matchesQuery(query: String): Boolean =
    query.isEmpty() ||
        getDisplayName().contains(query, ignoreCase = true) ||
        getPrimaryIp().contains(query) ||
        os?.contains(query, ignoreCase = true) == true ||
        (!app.isNullOrEmpty() && client().contains(query, ignoreCase = true))

/** The last tab picked by hand, for the next visit. A per-device preference, like the theme. */
private const val PEERS_TAB_PREF = "peers_tab"

/** [completed] is present while this peer still has samples to publish. */
private data class PeerPingRun(val latest: PeerPingState, val completed: Int? = null)

/** How long a load waits out a daemon that is still coming up before it prints the failure,
 *  and how often it asks again meanwhile. The start screen's own wait is 15 s
 *  (DaemonStoppedState); by then the socket is long there. */
private const val STATUS_GRACE_MS = 10_000L
private const val STATUS_RETRY_MS = 1_000L

private fun storedPeerTab(context: Context): PeerTab {
    val name = GlobalSettings.getString(context, PEERS_TAB_PREF, PeerTab.ALL.name)
    return PeerTab.entries.firstOrNull { it.name == name } ?: PeerTab.ALL
}

/** The search field's slot until a layout measures it: CompactSearchBar's 40 dp and the
 *  8 dp above and below. */
private val SEARCH_SLOT_HEIGHT = 56.dp

/**
 * How far the peers list's search field is out, from 0 to 1, and the scrolling that moves it.
 *
 * A pull down at the top of the list draws it out under the finger; let go, it settles open
 * past half its height and folds back short of that. Empty, it folds again as soon as the
 * list is scrolled on — before the list itself moves, the way a collapsing top bar goes —
 * and while [pinned], with text in it, it stays. [shown] is a saveable state, so a rotation
 * leaves the field as it was.
 */
@Stable
private class SearchReveal(
    shown: MutableFloatState,
    private val scope: CoroutineScope,
    /** The field's full height in pixels; the screen's layout keeps it measured. */
    var heightPx: Float,
    private val pinned: () -> Boolean
) {
    var fraction by shown
        private set
    private var settling: Job? = null

    fun animateTo(target: Float) {
        settling?.cancel()
        settling = scope.launch { animate(fraction, target) { value, _ -> fraction = value } }
    }

    /** Moves the field by [delta] pixels, as far as it goes; returns the pixels that took. */
    private fun drag(delta: Float): Float {
        if (heightPx <= 0f) return 0f
        settling?.cancel()
        val before = fraction
        fraction = (before + delta / heightPx).coerceIn(0f, 1f)
        return (fraction - before) * heightPx
    }

    val connection = object : NestedScrollConnection {
        // The list moving on folds the field first.
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (available.y < 0f && fraction > 0f && !pinned()) Offset(0f, drag(available.y)) else Offset.Zero

        // The pull is what the list could not take at its top. A finger's only: a fling that
        // runs into the top was not asking for the search.
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            if (available.y > 0f && source == NestedScrollSource.UserInput && fraction < 1f) Offset(0f, drag(available.y))
            else Offset.Zero

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (fraction > 0f && fraction < 1f) animateTo(if (fraction >= 0.5f || pinned()) 1f else 0f)
            return Velocity.Zero
        }
    }
}
