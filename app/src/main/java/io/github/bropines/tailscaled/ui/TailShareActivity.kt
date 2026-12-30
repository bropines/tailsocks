package io.github.bropines.tailscaled.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import appctr.Appctr
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import io.github.bropines.tailscaled.ui.theme.TailSocksTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val EXTRA_PEER = "peer"

/** Direct entry from a peer, QR scanner, settings or notification. */
class TailShareActivity : FilesHostActivity()

/** Keep the draft and activity-result launchers scoped to the current account.
 * External SEND intents only get the composer, never the private Files tabs. */
abstract class FilesHostActivity : ComponentActivity() {
    private val composer: ShareComposeModel by viewModels()
    private val exports: ShareExportModel by viewModels()
    private var revision by mutableIntStateOf(0)
    private lateinit var profile: String
    private val approvals = linkedMapOf<String, Pair<ShareEvent, ShareActions>>()
    private var foreground = false

    override fun onPause() {
        foreground = false
        approvals.clear()
        super.onPause()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapContextWithLocale(newBase))
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        if (AccountManager.activeId(this) != profile) finish() else revision++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val account = AccountManager.getActiveAccount(this)
        profile = account.id
        val dir = TailShare.directory(this, profile) ?: return finish()
        val importing = this is TailShareImportActivity
        if (composer.owner != null && composer.owner != profile) return finish()
        composer.owner = profile
        val draft = if (importing) shareDraft(this, intent) ?: run {
            android.widget.Toast.makeText(this, R.string.ts_invalid_share, android.widget.Toast.LENGTH_LONG).show()
            return finish()
        } else ShareDraft()
        val initial = intent.getStringExtra(EXTRA_PEER)
        composer.initialize(draft, initial)
        setContent {
            TailSocksTheme {
                var scanned by rememberSaveable { mutableStateOf(if (importing) null else intent.getStringExtra(SHARE_PAIR_CODE)) }
                var page by rememberSaveable { mutableStateOf(when {
                    importing -> SharePage.SEND
                    scanned != null -> SharePage.PAIR
                    intent.getBooleanExtra(SHARE_INBOX, false) -> SharePage.INBOX
                    else -> SharePage.SEND
                }) }
                var previous by rememberSaveable { mutableStateOf(SharePage.SEND) }
                var pairedFromSettings by rememberSaveable { mutableStateOf(false) }
                val settings = page == SharePage.SETTINGS || page == SharePage.PAIR
                fun pair() {
                    pairedFromSettings = page == SharePage.SETTINGS
                    if (!settings) previous = page
                    page = SharePage.PAIR
                }
                fun back() {
                    when {
                        page == SharePage.PAIR && pairedFromSettings -> page = SharePage.SETTINGS
                        settings -> page = previous
                        else -> finish()
                    }
                }
                val header: @Composable (SharePage) -> Unit = { screen ->
                    AppTopBar(title = stringResource(when (screen) {
                        SharePage.SETTINGS -> R.string.ts_settings
                        SharePage.PAIR -> R.string.ts_add_device
                        else -> if (importing) R.string.tailshare else R.string.files_hub_title
                    }), subtitle = account.name, onBack = { back() }) {
                        if (!importing && screen != SharePage.SETTINGS && screen != SharePage.PAIR) {
                            IconButton(onClick = { pair() }) { Icon(Icons.Default.QrCodeScanner, stringResource(R.string.ts_pairing)) }
                            IconButton(onClick = { previous = page; page = SharePage.SETTINGS }) {
                                Icon(Icons.Default.Settings, stringResource(R.string.ts_settings))
                            }
                        } else IconButton(onClick = { revision++ }) {
                            Icon(Icons.Default.Refresh, stringResource(R.string.ts_refresh))
                        }
                    }
                }
                val content: @Composable (Boolean, @Composable () -> Unit) -> Unit = { visible, fileTabs ->
                    val scope = rememberCoroutineScope()
                    val export = shareExportAction(exports)
                    var state by remember { mutableStateOf(ShareReply()) }
                    var loaded by remember { mutableStateOf(false) }
                    var enabled by remember { mutableStateOf(false) }
                    val clipboard = Feature.CLIPBOARD_ACTIONS.offered()
                    var actions by remember(revision, clipboard) { mutableStateOf(shareActions(this@FilesHostActivity, clipboard)) }
                    var devices by remember { mutableStateOf(emptyMap<String, io.github.bropines.tailscaled.models.PeerData>()) }
                    val peers = remember(devices) { devices.mapValues { it.value.getDisplayName() } }
                    var mode by remember { mutableStateOf(ShareRoute.AUTO) }
                    val peer = ShareRoutes.canonical(state, composer.peer)
                    var nearby by remember(state.lanIP, state.self) { mutableStateOf(emptyList<ShareNeighbor>()) }
                    var searching by remember { mutableStateOf(false) }
                    var scanAgain by remember { mutableIntStateOf(0) }
                    var ambiguous by remember { mutableStateOf(false) }
                    var busy by remember { mutableStateOf(false) }
                    var outgoingBusy by remember { mutableStateOf(false) }
                    val sendingDir by TailShare.sending.collectAsState()
                    var message by remember { mutableStateOf("") }
                    var strict by remember { mutableStateOf(false) }
                    if (visible && page == SharePage.INBOX) MarkReceiptsSeen(profile, true)
                    val events by TailShare.incoming.collectAsState()
                    var saved by remember { mutableStateOf(emptyList<ShareEvent>()) }
                    val previewPath = remember(state.self) { mutableStateOf<String?>(null) }
                    val queue by ShareQueue.items.collectAsState()
                    val path = dir.absolutePath
                    val sending = sendingDir == path
                    val fileBusy = composer.preparing.isNotEmpty() || queue.values.any {
                        it.job.dir == path && it.job.self == state.self && it.status in setOf("sending", "queued")
                    }
                    val waiting = sending || outgoingBusy || composer.sendingText
                    val supported = TailShare.supported(this)
                    LaunchedEffect(revision) {
                        mode = withContext(Dispatchers.IO) { ShareRoute.read(dir) }
                        enabled = withContext(Dispatchers.IO) { TailShare.enabled(dir) }
                        strict = TailnetReach.isStrict(this@FilesHostActivity) &&
                            ReachPort(28116) !in TailnetReach.extraOpen(this@FilesHostActivity)
                        // Applying settings is asynchronous. Bounded refresh only while the screen opens.
                        for (attempt in 0..5) {
                            val snapshot = withContext(Dispatchers.IO) { reply { Appctr.shareStateJSON() } }
                            state = if (snapshot.dir == path) snapshot else ShareReply()
                            if (!supported || (!enabled && !state.listening) || (enabled && state.listening && state.route == mode.key)) break
                            delay(350)
                        }

                        if (state.listening && state.self.isNotBlank()) {
                            state = state.copy(links = withContext(Dispatchers.IO) { ShareRoutes.read(state) })
                            composer.peer = ShareRoutes.canonical(state, composer.peer)
                            saved = withContext(Dispatchers.IO) {
                                ShareQueue.restore(state)
                                if (importing) emptyList() else ShareFiles.saved(path, state.self)
                            }
                        }
                        devices = withContext(Dispatchers.IO) {
                            DaemonStatus.readOrNull()?.peers?.values.orEmpty().mapNotNull { p ->
                                p.id?.takeIf { it.isNotBlank() }?.let { it to p }
                            }.toMap()
                        }
                        loaded = true
                    }
                    fun runAction(success: Int, outgoing: Boolean = false, action: () -> ShareReply) {
                        // A long outbound wait must leave incoming decisions and the switch live.
                        if (busy || (outgoing && waiting)) return
                        if (outgoing) outgoingBusy = true else busy = true
                        message = ""
                        composer.receipt = null
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                if (AccountManager.activeId(this@FilesHostActivity) == profile) action() else ShareReply()
                            }
                            message = when {
                                result.error == "cancelled" -> getString(R.string.ts_cancelled)
                                !result.ok -> getString(R.string.ts_failed, result.error.ifBlank { "inactive" })
                                success != 0 -> getString(success)
                                else -> ""
                            }
                            if (outgoing) outgoingBusy = false else busy = false
                            revision++
                        }
                    }
                    val current = events.filter { it.dir == path && it.self == state.self }
                    val offers = current.count { it.kind == "offer" }
                    val active = enabled && supported && state.listening && state.self.isNotBlank() && state.route == mode.key
                    val discover = active && visible && !importing && !busy && !waiting && !fileBusy &&
                        mode != ShareRoute.TAILSCALE && (page == SharePage.SEND || page == SharePage.PAIR)
                    LaunchedEffect(discover, revision, scanAgain, page) {
                        if (!discover) return@LaunchedEffect
                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            try {
                                while (true) {
                                    val snapshot = withContext(Dispatchers.IO) { reply { Appctr.shareStateJSON() } }
                                    if (snapshot.dir != path || snapshot.self != state.self || snapshot.route != state.route ||
                                        snapshot.lanIP != state.lanIP || snapshot.lanError != state.lanError) {
                                        revision++
                                        break
                                    }
                                    if (snapshot.discoveryActive) {
                                        searching = true
                                        val result = withContext(Dispatchers.IO) { reply { Appctr.shareLanDiscover(path) } }
                                        nearby = result.peers.filter { it.id !in snapshot.pins && it.id != "lan:" + snapshot.lanIP }
                                        searching = false
                                    } else if (snapshot.lanIP.isEmpty()) {
                                        ambiguous = withContext(Dispatchers.IO) {
                                            runCatching { AppJson.decodeFromString<List<String>>(Appctr.sharePhysicalAddressesJSON()).size > 1 }.getOrDefault(false)
                                        }
                                    }
                                    delay(30_000)
                                }
                            } finally { searching = false }
                        }
                    }
                    val canConfigure = !busy && !waiting && !fileBusy && current.none { it.kind == "progress" || it.kind == "offer" }
                    fun toggle() {
                        val on = !enabled
                        runAction(0) { ShareReply(ok = TailShare.setEnabled(applicationContext, profile, on)) }
                    }
                    DisposableEffect(page, visible) {
                        onDispose { approvals.clear() }
                    }
                    // Keep the destination at the same offset through a cancelled or completed gesture.
                    val scrolls = SharePage.entries.associateWith { key(it) { rememberScrollState() } }
                    val body: @Composable (SharePage) -> Unit = { screen ->
                    Column(Modifier.fillMaxSize()) {
                        if (screen != SharePage.SETTINGS && screen != SharePage.PAIR && !importing) {
                            SharePageTiles(screen, offers) { page = it }
                        }
                        val scroll = scrolls.getValue(screen)
                        Column(
                            Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).readableWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (!loaded) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                return@Column
                            }
                            if (importing && (!active || ShareRoutes.recipients(state).isEmpty())) {
                                ShareEmpty(Icons.Default.Devices, stringResource(R.string.ts_add_device), stringResource(R.string.ts_setup))
                                FilledTonalButton(modifier = Modifier.fillMaxWidth(), onClick = {
                                    startActivity(Intent(this@FilesHostActivity, TailShareActivity::class.java))
                                }) { Text(stringResource(R.string.tailshare)) }
                                return@Column
                            }
                            if (busy || waiting || export.pending != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (exports.copying) Text(stringResource(R.string.ts_saving))
                            if (exports.message != 0) Text(stringResource(exports.message))
                            if (message.isNotBlank()) Text(message)
                            composer.receipt?.let { receipt ->
                                Text(
                                    when {
                                        receipt.ok -> stringResource(R.string.ts_delivered)
                                        receipt.error == "cancelled" -> stringResource(R.string.ts_cancelled)
                                        receipt.error == "rejected" -> stringResource(R.string.ts_error_rejected)
                                        receipt.error == "unpaired" -> stringResource(R.string.ts_error_unpaired)
                                        receipt.error == "busy" -> stringResource(R.string.ts_error_busy)
                                        receipt.error == "expired" -> stringResource(R.string.ts_error_expired)
                                        else -> stringResource(R.string.ts_failed, receipt.error.ifBlank { "inactive" })
                                    },
                                    color = if (receipt.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                            }
                            if (screen == SharePage.SETTINGS) {
                                TaildropGroup {
                                    Row(Modifier.fillMaxWidth().toggleable(enabled, enabled = !busy && (enabled || supported), role = Role.Switch) {
                                        toggle()
                                    }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                            Text(stringResource(R.string.ts_enable), style = MaterialTheme.typography.titleSmall)
                                            Text(stringResource(if (supported) R.string.ts_summary else R.string.ts_mode),
                                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Switch(enabled, null, enabled = !busy && (enabled || supported))
                                    }
                                }
                                ShareNetwork(mode, state, canConfigure) { next ->
                                    runAction(0) { ShareReply(ok = ShareLan.route(applicationContext, profile, next)) }
                                }
                                ShareActionSettings(actions) { actions = it }
                                FileStartChoice()
                                if (active) {
                                    TaildropGroup {
                                        ShareRow(stringResource(R.string.ts_add_device), Icons.Default.QrCodeScanner,
                                            stringResource(R.string.ts_pair_hint)) { pair() }
                                        TaildropRowDivider()
                                        TransferLimits(state, canConfigure) { quota, rate, streams ->
                                            val self = state.self
                                            runAction(R.string.ts_saved_limits) { reply { Appctr.shareSetLimits(path, self, quota, rate, streams) } }
                                        }
                                    }
                                    if (state.pins.isNotEmpty()) TaildropSectionHeading(stringResource(R.string.ts_trust_list), state.pins.size)
                                    for ((id, pin) in state.pins) key(id, pin) {
                                        ShareFold(peers[id] ?: id, Icons.Default.Devices, if (id in peers) id else null) {
                                            SelectionContainer { Text(pin, style = MaterialTheme.typography.bodySmall) }
                                            CopyValue(pin)
                                            if (!id.startsWith("lan:") && state.pins.keys.any { it.startsWith("lan:") }) {
                                                Text(stringResource(R.string.ts_link_routes), style = MaterialTheme.typography.titleSmall)
                                                Text(stringResource(R.string.ts_link_help), style = MaterialTheme.typography.bodySmall)
                                                val available = state.pins.keys.filter { it.startsWith("lan:") &&
                                                    (it !in state.links.values || state.links[id] == it) }
                                                for (lanId in listOf<String?>(null) + available) {
                                                    ShareRow(lanId ?: stringResource(R.string.ts_unlinked), Icons.Default.Wifi,
                                                        checked = state.links[id] == lanId, enabled = canConfigure) {
                                                        runAction(0) { ShareReply(ok = ShareRoutes.bind(state, id, lanId)) }
                                                    }
                                                }
                                            }
                                            OutlinedButton(enabled = !busy && !waiting, onClick = {
                                                runAction(R.string.ts_ready, outgoing = true) { reply { Appctr.shareProbe(path, id) } }
                                            }) { Text(stringResource(R.string.ts_probe)) }
                                            TextButton(enabled = canConfigure, onClick = {
                                                runAction(R.string.ts_unpaired) {
                                                    val node = state.links.entries.firstOrNull { it.key == id || it.value == id }?.key
                                                    if (node != null && !ShareRoutes.bind(state, node, null)) ShareReply(error = "storage")
                                                    else reply { Appctr.sharePin(path, id, "") }
                                                }
                                            }) { Text(stringResource(R.string.ts_unpin), color = MaterialTheme.colorScheme.error) }
                                        }
                                    }
                                }
                                return@Column
                            }
                            if (screen == SharePage.SEND && !importing && enabled) {
                                ShareNetwork(mode, state, canConfigure) { next ->
                                    runAction(0) { ShareReply(ok = ShareLan.route(applicationContext, profile, next)) }
                                }
                            }
                            if (!active) {
                                val hint = when {
                                    !supported -> stringResource(R.string.ts_mode)
                                    !enabled -> stringResource(R.string.ts_summary)
                                    else -> stringResource(R.string.ts_inactive, state.error.ifEmpty { "inactive" })
                                }
                                ShareEmpty(Icons.Default.Share, stringResource(R.string.tailshare), hint)
                                if (supported) Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                                    if (enabled) revision++ else toggle()
                                }) { Text(stringResource(if (enabled) R.string.ts_refresh else R.string.ts_enable)) }
                                return@Column
                            }
                            if (screen == SharePage.PAIR) {
                                SharePairing(state, peers, canConfigure, revision,
                                    change = { ip -> runAction(0) { ShareReply(ok = ShareLan.change(applicationContext, profile, ip)) } },
                                    scanned = scanned, consumed = { scanned = null },
                                    nearby = nearby, searching = searching, refresh = { scanAgain++ },
                                    trust = { pair ->
                                        val id = pair.id
                                        runAction(R.string.ts_paired) {
                                            val result = reply { Appctr.sharePin(path, id, pair.fingerprint) }
                                            if (result.ok) runOnUiThread {
                                                composer.peer = id
                                                composer.attach = false
                                                page = SharePage.SEND
                                            }
                                            result
                                        }
                                    })
                                return@Column
                            }
                            val history = screen == SharePage.HISTORY
                            if (screen == SharePage.INBOX || history) {
                                if (screen == SharePage.INBOX) {
                                    if (strict && mode != ShareRoute.LAN) TaildropMutedLine(stringResource(R.string.ts_strict), Icons.Default.Info)
                                    if (!TailShare.canNotify(this@FilesHostActivity)) TaildropMutedLine(stringResource(R.string.ts_notifications), Icons.Default.NotificationsOff)
                                }
                                val transfers = (current + saved.filter { it.self == state.self && it.dir == path })
                                    .distinctBy { it.path.ifEmpty { it.id } }
                                    .filter { if (history) it.kind in setOf("received", "failed") else it.kind != "failed" }
                                    .sortedBy { when (it.kind) { "offer" -> 0; "progress" -> 1; else -> 2 } }
                                val hasQueue = queue.values.any { it.job.dir == path && it.job.self == state.self &&
                                    it.status !in setOf("sending", "queued", "removing") }
                                if (history) {
                                    ShareQueueList(state, true, peers) { _, _ -> }
                                    if (active) {
                                        var partials by remember(path, state.self) { mutableStateOf(emptyList<PartialDownload>()) }
                                        val activeIds = current.filter { it.kind == "progress" }.map { it.id }
                                        LaunchedEffect(revision, state.self, activeIds, page) {
                                            partials = withContext(Dispatchers.IO) {
                                                reply { Appctr.sharePartialsJSON(path, state.self) }.partials
                                            }
                                        }
                                        PartialControls(!busy, partials) { key ->
                                            runAction(R.string.ts_cleaned) {
                                                reply {
                                                    if (key == null) Appctr.shareClearPartials(path, state.self)
                                                    else Appctr.shareDiscardPartial(path, state.self, key)
                                                }
                                            }
                                        }
                                    }
                                }
                                if (transfers.isEmpty() && !(history && (hasQueue || active))) ShareEmpty(
                                    if (history) Icons.Default.History else Icons.Default.Inbox,
                                    stringResource(if (history) R.string.ts_empty_history else R.string.ts_empty_inbox),
                                    stringResource(if (history) R.string.ts_history_hint else R.string.ts_inbox_hint)
                                )

                                var shown by rememberSaveable(screen) { mutableIntStateOf(12) }
                                for ((section, entries) in transfers.take(shown + offers).groupBy {
                                    when (it.kind) {
                                        "offer" -> R.string.ts_requests
                                        "progress" -> R.string.ts_receiving
                                        else -> if (history) R.string.ts_in else R.string.ts_arrived
                                    }
                                }) {
                                    TaildropSectionHeading(stringResource(section), entries.size)
                                    TaildropGroup {
                                        for ((index, event) in entries.withIndex()) {
                                            if (index > 0) TaildropRowDivider()
                                            key(event.id, event.kind) {
                                                if (screen == page && visible && !history && event.kind == "received") LaunchedEffect(event.id) {
                                                    val (offer, consent) = approvals.remove(event.id) ?: return@LaunchedEffect
                                                    val action = consent.action(offer, event) ?: return@LaunchedEffect
                                                    val view = when (action) {
                                                        ShareActions.Action.APP, ShareActions.Action.BROWSER -> withContext(Dispatchers.IO) {
                                                            runCatching { receivedLinkIntent(applicationContext, event, action == ShareActions.Action.BROWSER) }.getOrNull()
                                                        }
                                                        else -> null
                                                    }
                                                    if (!visible || !foreground || AccountManager.activeId(applicationContext) != profile ||
                                                        event !in TailShare.incoming.value ||
                                                        shareActions(applicationContext, clipboard).action(offer, event) != action) return@LaunchedEffect
                                                    when (action) {
                                                        ShareActions.Action.COPY -> copyToClipboard(this@FilesHostActivity, getString(R.string.tailshare),
                                                            event.text, getString(R.string.ts_copied), sensitive = true)
                                                        ShareActions.Action.PREVIEW -> previewPath.value = event.path
                                                        ShareActions.Action.SAVE -> if (export.pending == null) export.launch(event)
                                                        else -> if (view == null || !tryStartActivity(view)) message = getString(R.string.ts_view_error)
                                                    }
                                                }
                                                ShareIncoming(event, peers[state.links.entries.firstOrNull { it.value == event.peerId }?.key ?: event.peerId], !busy, previewPath, export, actions, removed = {
                                                    saved = saved.filterNot { it.path == event.path }
                                                }) { decision ->
                                                    val accept = decision == IncomingDecision.ACCEPT
                                                    if (accept && !busy && event.kind == "offer") {
                                                        while (approvals.size >= 32) approvals.remove(approvals.keys.first())
                                                        approvals[event.id] = event to actions
                                                    } else approvals.remove(event.id)
                                                    runAction(0) {
                                                        val result = reply {
                                                            when {
                                                                decision == IncomingDecision.PAUSE -> Appctr.sharePause(path, event.id)
                                                                event.kind == "progress" -> Appctr.shareAbort(path, event.id)
                                                                accept -> Appctr.shareAccept(path, event.id)
                                                                else -> Appctr.shareReject(path, event.id)
                                                            }
                                                        }
                                                        runOnUiThread {
                                                            if (result.ok) TailShare.decision(applicationContext, event, accept)
                                                            else approvals.remove(event.id)
                                                        }
                                                        result
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                if (transfers.size > shown + offers) TextButton(onClick = { shown += 12 }) {
                                    Text(stringResource(R.string.ts_more))
                                }
                                return@Column
                            }
                            SharePreparations(composer, state.self)
                            if (waiting) Text(stringResource(R.string.ts_wait))
                            if (sending) OutlinedButton(enabled = !busy, onClick = {
                                runAction(R.string.ts_cancelled) { reply { Appctr.shareCancel(path) } }
                            }) { Text(stringResource(R.string.ts_cancel)) }
                            ShareQueueList(state, peers = peers) { uuid, discard ->
                                // A pause request can race the final acknowledgement. Only the queue knows the outcome.
                                runAction(0) { reply { if (discard) Appctr.shareDiscardSend(path, uuid) else Appctr.shareCancelFile(path, uuid) } }
                            }
                            val finished = queue.values.filter { it.job.dir == path && it.job.self == state.self &&
                                it.status !in setOf("queued", "sending", "removing") }
                            if (importing) ShareQueueList(state, true, peers) { _, _ -> }
                            else if (finished.isNotEmpty()) {
                                val last = finished.last()
                                TaildropGroup {
                                    ShareRow(last.job.name, if (last.status == "delivered") Icons.Default.CheckCircle else Icons.Default.History,
                                        stringResource(if (last.status == "delivered") R.string.ts_delivered else R.string.ts_recent)) {
                                        page = SharePage.HISTORY
                                    }
                                }
                            }
                            if (!importing) {
                                if (mode != ShareRoute.TAILSCALE && state.lanIP.isBlank() && (mode == ShareRoute.LAN || ambiguous))
                                    TaildropMutedLine(stringResource(if (ambiguous) R.string.ts_route_ambiguous else R.string.ts_route_off), Icons.Default.WifiOff)
                                NearbyDevices(nearby, false) {
                                    scanned = SharePair(it.id, it.fingerprint).code()
                                    pair()
                                }
                            }
                            ShareRecipients(devices, ShareRoutes.recipients(state), peer, !busy && !waiting,
                                choose = { composer.peer = it; composer.attach = false; message = ""; composer.receipt = null },
                                pair = if (importing) null else ({ pair() }))
                            val lanOff = peer.startsWith("lan:") && state.lanIP.isEmpty()
                            val target = if (lanOff || peer != composer.peer) null else state.recipient(peer)
                            if (lanOff) Text(stringResource(R.string.ts_need_lan))
                            ShareComposer(composer, state, target != null && !busy && !waiting, preview = screen != page) { value, link ->
                                if (target != null) {
                                    message = ""
                                    composer.sendText(applicationContext, state, target, value, link)
                                }
                            }
                        }
                    }
                    }
                    if (!settings) {
                        body(page)
                    } else {
                        // Only the presentation is drawn twice. The transfer session, LAN discovery,
                        // read markers and consent handling still belong to the visible page.
                        val parent = if (page == SharePage.PAIR && pairedFromSettings) SharePage.SETTINGS else previous
                        PredictiveBackContainer(onBack = { back() }, previousContent = {
                            Scaffold(
                                modifier = Modifier.clearAndSetSemantics { },
                                topBar = {
                                    Column {
                                        header(parent)
                                        if (parent != SharePage.SETTINGS) fileTabs()
                                    }
                                }
                            ) { padding -> Box(Modifier.padding(padding)) { body(parent) } }
                        }) {
                            Scaffold(topBar = { header(page) }) { padding ->
                                Box(Modifier.padding(padding)) { body(page) }
                            }
                        }
                    }
                }
                if (!importing) {
                    val first = remember {
                        if (this@FilesHostActivity is TailShareActivity) "TailShare"
                        else if (intent.getBooleanExtra(FilesActivity.EXTRA_OPEN_TAILDROP, false)) "Taildrop"
                        else GlobalSettings.getString(this@FilesHostActivity, FILES_START, "TailDrive")
                    }
                    FilesScreen(
                        onBack = { finish() },
                        openTaildrop = first == "Taildrop" || intent.getBooleanExtra(FilesActivity.EXTRA_OPEN_TAILDROP, false),
                        openShare = first == "TailShare",
                        sendDrop = intent.getBooleanExtra(FilesActivity.EXTRA_SEND_TAILDROP, false),
                        inboxOpen = intent.getBooleanExtra(OPEN_DROP_INBOX, false),
                        shareDetail = settings,
                        shareHeader = { header(page) },
                        shareContent = content
                    )
                } else {
                    PredictiveBackContainer(onBack = { finish() }, popsInAppState = false) {
                        Scaffold(topBar = { header(page) }) { padding ->
                            Box(Modifier.padding(padding)) { content(true) {} }
                        }
                    }
                }
            }
        }
    }

    private fun reply(call: () -> String): ShareReply =
        runCatching { AppJson.decodeFromString<ShareReply>(call()) }.getOrDefault(ShareReply())
}

@Composable
internal fun CopyValue(value: String) {
    val context = LocalContext.current
    if (Feature.CLIPBOARD_ACTIONS.offered()) TextButton(onClick = {
        copyToClipboard(context, context.getString(R.string.tailshare), value, context.getString(R.string.ts_copied), sensitive = true)
    }) { Text(stringResource(R.string.ts_copy)) }
}

@Composable
private fun ShareIncoming(event: ShareEvent, name: String?, enabled: Boolean, previewPath: MutableState<String?>, export: ShareExportAction, actions: ShareActions, removed: () -> Unit, decide: (IncomingDecision) -> Unit) {
    val context = LocalContext.current
    val received = event.kind == "received"
    var open by rememberSaveable(event.id) { mutableStateOf(false) }
    val expanded = open || (event.type == "image" && previewPath.value == event.path)
    val label = when (event.type) {
        "batch" -> stringResource(R.string.ts_count, event.count)
        "text" -> stringResource(R.string.ts_text)
        "image" -> stringResource(R.string.ts_image)
        "file" -> stringResource(R.string.ts_file)
        else -> stringResource(R.string.ts_url)
    }
    val icon = when (event.type) {
        "text" -> Icons.Default.Notes
        "image" -> Icons.Default.Image
        "batch" -> Icons.Default.Folder
        "file" -> Icons.Default.Description
        else -> Icons.Default.Link
    }
    TransferRow(event.name.ifBlank { label }, event.peerId, name, event.size, icon,
        if (received) stringResource(if (event.inFolder) R.string.ts_in_folder else R.string.ts_received_short) else null,
        failed = event.kind == "failed", expanded = expanded.takeIf { received }) {
        if (event.path.isNotEmpty() && previewPath.value == event.path) previewPath.value = null
        open = !expanded
    }
    if (!received || expanded) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (event.kind == "failed") {
                Text(stringResource(R.string.ts_error_incoming), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { TailShare.dismiss(context, event) }) { Text(stringResource(R.string.ts_dismiss)) }
            } else if (event.kind == "progress") {
                ShareProgress(event.done, event.size, event.rate, event.eta)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (event.type in setOf("file", "image", "batch")) {
                        OutlinedButton(onClick = { decide(IncomingDecision.PAUSE) }, enabled = enabled) { Text(stringResource(R.string.ts_pause)) }
                    }
                    TextButton(onClick = { decide(IncomingDecision.STOP) }, enabled = enabled) { Text(stringResource(R.string.ts_abort)) }
                }
            } else if (event.kind == "offer") {
                val acceptLabel = when {
                    event.type == "text" && actions.copy -> R.string.ts_accept_copy
                    event.type == "link" && (actions.web || actions.apps) -> R.string.ts_accept_link
                    event.type == "image" && actions.preview -> R.string.ts_accept_preview
                    else -> R.string.ts_accept
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { decide(IncomingDecision.ACCEPT) }, enabled = enabled) { Text(stringResource(acceptLabel)) }
                    TextButton(onClick = { decide(IncomingDecision.STOP) }, enabled = enabled) { Text(stringResource(R.string.ts_reject)) }
                }
            } else if (event.type in setOf("file", "image", "batch")) {
                if (event.inFolder) {
                    TextButton(onClick = { TailShare.dismiss(context, event) }) { Text(stringResource(R.string.ts_dismiss)) }
                } else {
                    Text(stringResource(if (event.saveFailed) R.string.ts_save_failed_cache else R.string.ts_cache_notice),
                        style = MaterialTheme.typography.bodySmall)
                    SavedShare(event, previewPath, export, removed)
                }
            } else {
                val value = if (event.type == "text") event.text else event.url
                SelectionContainer { Text(value) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (event.type == "link") ShareOpenLink(event)
                    CopyValue(value)
                    TextButton(onClick = { TailShare.dismiss(context, event) }) { Text(stringResource(R.string.ts_dismiss)) }
                }
            }
        }
    }
}

@Composable
private fun TransferLimits(state: ShareReply, enabled: Boolean, save: (Long, Long, Long) -> Unit) {
    var visible by remember(state.self) { mutableStateOf(false) }
    ShareRow(stringResource(R.string.ts_limits), Icons.Default.Speed, stringResource(R.string.ts_limit_line,
        state.quota shr 30, state.effectiveStreams), enabled = enabled) { visible = true }
    if (!visible) return
    var quota by remember(state.quota) { mutableStateOf((state.quota shr 30).toString()) }
    var rate by remember(state.rate) { mutableStateOf((state.rate shr 10).toString()) }
    var streams by remember(state.streams) { mutableStateOf(state.streams.toString()) }
    val count = streams.toLongOrNull() ?: 0L
    val space = quota.toLongOrNull() ?: -1
    val speed = rate.toLongOrNull() ?: -1
    val valid = count in 1..32 && space in 1..1024 && (speed == 0L || speed in 64..1048576)
    AppAlertDialog(
        title = { Text(stringResource(R.string.ts_limits)) },
        onDismissRequest = { visible = false },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.ts_limit_help))
                OutlinedTextField(
                    value = streams, onValueChange = { streams = it },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true, label = { Text(stringResource(R.string.ts_streams)) },
                    supportingText = { Text(stringResource(R.string.ts_stream_help, state.effectiveStreams)) },
                    isError = count !in 1..32
                )
                OutlinedTextField(value = quota, onValueChange = { quota = it }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true, label = { Text(stringResource(R.string.ts_quota)) })
                OutlinedTextField(value = rate, onValueChange = { rate = it }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true, label = { Text(stringResource(R.string.ts_cap)) })
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && valid, onClick = {
                visible = false
                save(space shl 30, speed shl 10, count)
            }) { Text(stringResource(R.string.ts_save_limits)) }
        },
        dismissButton = { TextButton(onClick = { visible = false }) { Text(stringResource(R.string.ts_dismiss)) } }
    )
}

private enum class IncomingDecision { ACCEPT, PAUSE, STOP }

@Composable
private fun PartialControls(enabled: Boolean, list: List<PartialDownload>, clear: (String?) -> Unit) {
    var selected by remember { mutableStateOf<PartialDownload?>(null) }
    val context = LocalContext.current
    if (list.isNotEmpty()) TaildropGroup {
        list.forEachIndexed { index, item ->
            if (index > 0) TaildropRowDivider()
            ShareRow(ShareFiles.name(item.Name), Icons.Default.Pause,
                android.text.format.Formatter.formatFileSize(context, item.Done) + " / " +
                    android.text.format.Formatter.formatFileSize(context, item.Total), enabled = enabled) { selected = item }
        }
    }
    selected?.let { item ->
        AppAlertDialog(
            title = { Text(ShareFiles.name(item.Name)) },
            text = { Text(stringResource(R.string.ts_resume_hint)) },
            onDismissRequest = { selected = null },
            confirmButton = { TextButton(enabled = enabled, onClick = { selected = null; clear(item.Key) }) {
                Text(stringResource(R.string.ts_discard_one))
            } },
            dismissButton = { TextButton(onClick = { selected = null }) { Text(stringResource(R.string.ts_dismiss)) } }
        )
    }
    var confirm by remember { mutableStateOf(false) }
    ShareRow(stringResource(R.string.ts_cleanup), Icons.Default.DeleteSweep,
        stringResource(R.string.ts_resume_hint), enabled = enabled) { confirm = true }
    if (confirm) AppAlertDialog(
        title = { Text(stringResource(R.string.ts_cleanup)) },
        text = { Text(stringResource(R.string.ts_cleanup_confirm)) },
        onDismissRequest = { confirm = false },
        confirmButton = { TextButton(enabled = enabled, onClick = { confirm = false; clear(null) }) {
            Text(stringResource(R.string.ts_cleanup))
        } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel)) } }
    )
}
