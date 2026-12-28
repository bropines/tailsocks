package io.github.bropines.tailscaled.ui

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.edit
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import appctr.Appctr
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.AccountManager
import io.github.bropines.tailscaled.core.AppJson
import io.github.bropines.tailscaled.core.DaemonStatus
import io.github.bropines.tailscaled.core.ExitNodeCache
import io.github.bropines.tailscaled.core.GlobalSettings
import io.github.bropines.tailscaled.core.NetAddr
import io.github.bropines.tailscaled.core.ProxyState
import io.github.bropines.tailscaled.core.TailnetListener
import io.github.bropines.tailscaled.core.TailnetReach
import io.github.bropines.tailscaled.core.TailscaledService
import io.github.bropines.tailscaled.core.liveExitNodes
import io.github.bropines.tailscaled.models.StatusResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the home-screen widgets in step with the app — the only code that writes their state.
 *
 * A pass builds each widget's model once (WidgetModels.kt) and repaints an instance only when
 * its serialized model differs from what it shows: Glance itself republishes identical
 * output on every update, so this comparison is what makes the service's event-driven refresh
 * nearly free. Passes are serialized, and requests that arrive while one is queued fold into
 * it, so the refresh, the service's state changes, receivers and taps never interleave.
 *
 * Triggers: the service's daemon events and safety-net read (screen on) and its state changes (start, stop, the card),
 * waking the screen while it runs, an exit-node choice, a profile switch or rename, a
 * language change, and the system's own update (placement, the 30-minute period, a locale
 * change), which repaints from the cache without asking the daemon.
 */
object WidgetUpdates {
    private const val TAG = "WidgetUpdates"

    /** Once in this long, with the screen on, a pass repaints even an unchanged widget. */
    private const val SAFETY_REPAINT_MS = 30 * 60_000L
    /** The exit-node list is read from the daemon at most this often, unless asked for. */
    private const val LIVE_LIST_MS = 60_000L

    private const val PREFS = "widgets"
    private const val KEY_PENDING = "pending_toggle"

    /** How much a pass may ask the daemon for the exit-node list. */
    enum class Live { NEVER, WHEN_DUE, NOW }

    internal val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lock = Mutex()
    private val queued = AtomicBoolean(false)
    private val forceQueued = AtomicBoolean(false)

    // Guarded by [lock]. Empty after a process start, so the first pass repaints every
    // instance: whatever the launcher kept is replaced by the truth once per process.
    private val painted = HashMap<Int, String>()
    private var lastForcedAt = 0L
    private var lastLiveAt = 0L
    private var snapshotAccount: String? = null
    /**
     * Who was online at the last live read. A pass that does not read the daemon reuses it:
     * without it the rows would lose their online marks between reads and get them back a
     * minute later, a different model each time, so the widget was rewritten and repainted
     * for nothing. Dropped when the daemon is gone, where nobody's state is known.
     */
    private var lastOnline: Map<String, Boolean> = emptyMap()
    private var lastPulseSummary: ConnectionSummary? = null
    private var lastPeers: List<PinnedPeerRow> = emptyList()

    /** Asks for a pass soon; a pass already waiting absorbs this one. [force] repaints every instance. */
    fun request(context: Context, force: Boolean = false) {
        if (force) forceQueued.set(true)
        if (!queued.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch { refresh(app) }
    }

    /** Runs a pass now, after any pass in progress. */
    suspend fun refresh(context: Context, force: Boolean = false, live: Live = Live.WHEN_DUE) {
        lock.withLock {
            queued.set(false)
            val forced = forceQueued.getAndSet(false) || force
            try {
                pass(context.applicationContext, forced, live)
            } catch (e: Exception) {
                Log.w(TAG, "Widget refresh failed: ${e.message}")
            }
        }
    }

    /**
     * The system's update for [receiver] (placement, the period, a locale change): a forced
     * repaint, with the broadcast held open until it is done. The exit-node list is read from
     * an attached daemon when due, so a widget just placed lists the tailnet's nodes at once
     * rather than whatever the cache held; with no daemon it comes from the cache.
     */
    internal fun repaintFromSystem(receiver: BroadcastReceiver, context: Context) {
        val result = receiver.goAsync()
        val app = context.applicationContext
        scope.launch {
            try { refresh(app, force = true, live = Live.WHEN_DUE) } finally { result.finish() }
        }
    }

    /**
     * A tap on Start/Stop: decides on what is happening now and records the move, so every
     * instance shows Starting…/Stopping… until the service gets there or the time is up.
     */
    internal fun beginToggle(context: Context): Boolean {
        val running = ProxyState.isActualRunning(context)
        val now = System.currentTimeMillis()
        val target = toggleTarget(running, nextPending(storedPending(context), running, now))
        storePending(context, PendingToggle(target, now + PENDING_TOGGLE_MS))
        // Nothing may come to clear it if the service never starts: look again when its time is up.
        scope.launch {
            delay(PENDING_TOGGLE_MS + 500)
            request(context)
        }
        return target
    }

    /** Drops a recorded move that could not be carried out. */
    internal fun cancelToggle(context: Context) = storePending(context, null)

    private fun storedPending(context: Context): PendingToggle? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PENDING, null)
            ?.let { runCatching { AppJson.decodeFromString(PendingToggle.serializer(), it) }.getOrNull() }

    private fun storePending(context: Context, pending: PendingToggle?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            if (pending == null) remove(KEY_PENDING)
            else putString(KEY_PENDING, AppJson.encodeToString(PendingToggle.serializer(), pending))
        }
    }

    private suspend fun pass(context: Context, force: Boolean, live: Live) {
        val manager = GlanceAppWidgetManager(context)
        // Glance 1.1 caches the receiver-to-widget map across package upgrades.
        // Query Android by the manifest receiver so newly added types work immediately.
        val system = AppWidgetManager.getInstance(context)
        fun installed(receiver: Class<out BroadcastReceiver>): List<GlanceId> = buildList {
            for (id in system.getAppWidgetIds(ComponentName(context, receiver))) {
                val glanceId = try {
                    manager.getGlanceIdBy(id)
                } catch (_: IllegalArgumentException) {
                    // The launcher removed this instance between the two binder calls.
                    continue
                }
                add(glanceId)
            }
        }
        val serviceIds = installed(ServiceToggleWidgetReceiver::class.java)
        val exitIds = installed(ExitNodeToggleWidgetReceiver::class.java)
        val proxyIds = installed(ProxyInfoWidgetReceiver::class.java)
        val pulseIds = installed(MeshPulseWidgetReceiver::class.java)
        val accountIds = installed(AccountSwitcherWidgetReceiver::class.java)
        val pinnedIds = installed(PinnedPeersWidgetReceiver::class.java)
        val historyIds = installed(TransferHistoryWidgetReceiver::class.java)
        val sendIds = installed(TransferSendWidgetReceiver::class.java)
        if (historyIds.isEmpty() && sendIds.isEmpty() && serviceIds.isEmpty() && exitIds.isEmpty() && proxyIds.isEmpty() &&
            pulseIds.isEmpty() && accountIds.isEmpty() && pinnedIds.isEmpty()
        ) return

        val now = System.currentTimeMillis()
        val interactive = (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        val forced = force || (interactive && now - lastForcedAt >= SAFETY_REPAINT_MS)
        if (forced) lastForcedAt = now

        val res = TailscaledService.localized(context)
        val running = ProxyState.isActualRunning(context)
        val attached = Appctr.isRunning()
        val account = AccountManager.getActiveAccount(context)
        if (snapshotAccount != account.id || !attached) {
            snapshotAccount = account.id
            lastLiveAt = 0L
            lastOnline = emptyMap()
            lastPeers = emptyList()
            lastPulseSummary = null
        }
        val prefs = context.getSharedPreferences("appctr_${account.id}", Context.MODE_PRIVATE)
        val exitId = prefs.getString("exit_node_id", "").orEmpty()
        val exitIp = prefs.getString("exit_node_ip", "").orEmpty()

        val stored = storedPending(context)
        val pending = nextPending(stored, running, now)
        if (pending != stored) storePending(context, pending)

        // The daemon's exit-node/peer list: when due for exit/pulse/pinned widgets, and for the
        // service widget's label when the cache does not know the selected node's name.
        val cached = ExitNodeCache.read(prefs)
        val nameUnknown = exitId.isNotEmpty() && cached.none { it.id == exitId }
        val wantPeers = exitIds.isNotEmpty() || pulseIds.isNotEmpty() || pinnedIds.isNotEmpty()
        val wantLive = attached && live != Live.NEVER && (
            (wantPeers && (live == Live.NOW || forced || now - lastLiveAt >= LIVE_LIST_MS)) ||
                (serviceIds.isNotEmpty() && nameUnknown)
            )
        val status = if (wantLive) readStatus() else null
        if (wantLive && status != null) lastLiveAt = now
        val liveNodes = status?.let { liveExitNodes(it) }
        liveNodes?.let { ExitNodeCache.replace(prefs, it) }
        if (status != null) {
            lastOnline = onlineById(status)
            lastPulseSummary = summarize(status, exitIp)
            lastPeers = toPinnedPeerRows(status)
        }
        val online = lastOnline
        val options = exitNodeOptions(
            liveNodes, cached,
            prefs.getString("last_exit_node_id", "").orEmpty(), prefs.getString("last_exit_node_ip", "").orEmpty()
        )
        val rows = exitRows(options, online, exitId, exitIp, limit = Int.MAX_VALUE)
        val exitName = selectedExitName(rows, exitIp)

        val locale = res.resources.configuration.locales[0].toLanguageTag()
        val night = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S)
            (res.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        else null
        val exitLabel = if (exitIp.isNotEmpty()) res.getString(R.string.widget_exit_node_format, exitName) else ""
        val scalePct = GlobalSettings.getWidgetScalePct(context)
        if (historyIds.isNotEmpty() || sendIds.isNotEmpty()) {
            val feed = io.github.bropines.tailscaled.core.TransferFeed
            val data = feed.read(context, account.id)
            val pending = feed.pending(context, account.id)
            fun label(name: String, n: Int) = if (n == 0) name else "$name · " + if (n > 99) "99+" else n.toString()
            for ((send, ids) in listOf(false to historyIds, true to sendIds)) {
                if (ids.isEmpty()) continue
                val rows = mutableListOf<String>()
                val targets = mutableListOf<Boolean>()
                val compactRows = mutableListOf<String>()
                if (!send) {
                    if (pending > 0) {
                        rows += "TailShare · " + res.getString(R.string.transfer_pending, pending)
                        compactRows += res.getString(R.string.transfer_pending, pending)
                        targets += true
                    }
                    data.rows.take(5).forEach { row ->
                        val time = android.text.format.DateFormat.format("dd.MM HH:mm", row.at)
                        val protocol = if (row.share) "TailShare" else "Taildrop"
                        rows += "$time  $protocol · " + row.description(res)
                        compactRows += android.text.format.DateFormat.format("HH:mm", row.at).toString() + "  " + protocol
                        targets += row.share
                    }
                    if (rows.isEmpty()) rows += res.getString(R.string.transfer_empty)
                }
                val model = TransferWidgetModel(
                    res.getString(if (send) R.string.transfer_send else R.string.transfer_history), rows, targets, compactRows,
                    if (send) "Taildrop" else label("Taildrop", data.drop),
                    if (send) "TailShare" else label("TailShare", data.share + pending), scalePct, locale, night)
                val encoded = io.github.bropines.tailscaled.core.AppJson.encodeToString(TransferWidgetModel.serializer(), model)
                val widget = if (send) TransferSendWidget() else TransferHistoryWidget()
                ids.forEach { publish(context, manager, widget, it, encoded, forced) }
            }
        }

        val needStatus = serviceIds.isNotEmpty() || proxyIds.isNotEmpty() || pulseIds.isNotEmpty()
        val card = if (needStatus) TailscaledService.shownCardState() else null
        val backend = if (needStatus && card == null && attached) runCatching { Appctr.getBackendState() }.getOrDefault("") else ""
        val widgetStatus = if (needStatus) widgetStatus(running, pending, card, backend) else WidgetStatus.STOPPED
        val on = pending?.target ?: running
        val tailnetIp = if (needStatus && running && attached && widgetStatus == WidgetStatus.CONNECTED)
            firstIpv4(runCatching { Appctr.getSelfIPs() }.getOrDefault("")) else ""

        if (serviceIds.isNotEmpty()) {
            val model = ServiceWidgetModel(
                on = on,
                status = widgetStatus,
                statusText = res.getString(statusRes(widgetStatus)),
                profile = account.name,
                exitLabel = exitLabel,
                tailnetIp = tailnetIp,
                toggleLabel = res.getString(if (on) R.string.widget_service_stop else R.string.widget_service_start),
                refreshLabel = res.getString(R.string.widget_refresh),
                copyLabel = res.getString(R.string.widget_copy_ip),
                locale = locale,
                night = night,
                scalePct = scalePct,
            )
            val encoded = encodeModel(model)
            val widget = ServiceToggleWidget()
            serviceIds.forEach { publish(context, manager, widget, it, encoded, forced) }
        }

        if (exitIds.isNotEmpty()) {
            val base = ExitWidgetModel(
                accountId = account.id,
                title = res.getString(R.string.widget_exit_node_title),
                subtitle = exitLabel.ifEmpty { res.getString(R.string.widget_exit_node_inactive) },
                compactSubtitle = if (exitIp.isNotEmpty()) exitName else "",
                active = exitIp.isNotEmpty(),
                directLabel = res.getString(R.string.widget_exit_direct),
                emptyText = res.getString(R.string.main_no_exit_nodes),
                refreshLabel = res.getString(R.string.widget_refresh),
                offlineLabel = res.getString(R.string.widget_offline),
                locale = locale,
                night = night,
                scalePct = scalePct,
            )
            val bestLabel = if (rows.isNotEmpty()) res.getString(R.string.exit_best_title) else ""
            val widget = ExitNodeToggleWidget()
            exitIds.forEach { id ->
                // Each instance has its own favourites, so its own model.
                val config = readConfig(context, id)
                val model = base.copy(
                    bestLabel = if (config.showBest) bestLabel else "",
                    rows = instanceRows(rows, config.favourites),
                    favourites = config.favourites,
                )
                publish(context, manager, widget, id, encodeModel(model), forced)
            }
        }

        if (proxyIds.isNotEmpty()) {
            val socks5 = GlobalSettings.getString(context, "socks5", GlobalSettings.DEFAULT_SOCKS5)
            val lanEnabled = GlobalSettings.isLanAccessEnabled(context)
            val lanIp = NetAddr.lanIpv4()
            val tailnetReachable = proxyReachable(
                TailnetReach.net(context),
                TailnetListener.SOCKS5,
                TailnetReach.opened(context),
                lanEnabled
            )
            val statusText = res.getString(statusRes(widgetStatus))
            val toggleLabel = res.getString(if (on) R.string.widget_service_stop else R.string.widget_service_start)
            val widget = ProxyInfoWidget()
            proxyIds.forEach { id ->
                val config = readProxyConfig(context, id)
                val endpoint = resolveProxyEndpoint(
                    mode = config.mode,
                    configuredSocks5 = socks5,
                    lanAccessEnabled = lanEnabled,
                    lanIp = lanIp,
                    tailnetIp = tailnetIp,
                    tailnetReachable = tailnetReachable,
                )
                val model = ProxyWidgetModel(
                    accountId = account.id,
                    mode = config.mode,
                    modeBadge = res.getString(proxyModeRes(config.mode)),
                    title = res.getString(R.string.widget_proxy_title),
                    ip = endpoint.ip,
                    port = endpoint.port,
                    hostPort = endpoint.hostPort,
                    available = endpoint.available,
                    emptyText = endpoint.reason?.let { res.getString(proxyUnavailableRes(it)) }.orEmpty(),
                    copyIpLabel = res.getString(R.string.widget_proxy_copy_ip),
                    copyPortLabel = res.getString(R.string.widget_proxy_copy_port),
                    copyAllLabel = res.getString(R.string.widget_proxy_copy_all),
                    copyLinkLabel = res.getString(R.string.widget_proxy_copy_link),
                    qrLabel = res.getString(R.string.widget_proxy_show_qr),
                    refreshLabel = res.getString(R.string.widget_refresh),
                    showToggle = config.showToggle,
                    on = on,
                    status = widgetStatus,
                    statusText = statusText,
                    toggleLabel = toggleLabel,
                    locale = locale,
                    night = night,
                    scalePct = scalePct,
                )
                publish(context, manager, widget, id, encodeModel(model), forced)
            }
        }

        if (pulseIds.isNotEmpty()) {
            val summary = lastPulseSummary
            val onlineCount = summary?.online ?: 0
            val totalCount = summary?.total ?: 0
            val relay = summary?.homeRelay.orEmpty()
            val model = PulseWidgetModel(
                on = on,
                status = widgetStatus,
                statusText = res.getString(statusRes(widgetStatus)),
                title = res.getString(R.string.widget_pulse_title),
                online = onlineCount,
                total = totalCount,
                peersText = if (summary != null) res.getString(R.string.widget_pulse_peers_format, onlineCount, totalCount) else "",
                relay = relay,
                relayLabel = if (relay.isNotEmpty()) res.getString(R.string.widget_pulse_relay_format, relay) else "",
                tailnetIp = tailnetIp.ifEmpty { summary?.deviceIp.orEmpty() },
                refreshLabel = res.getString(R.string.widget_refresh),
                copyLabel = res.getString(R.string.widget_copy_ip),
                locale = locale,
                night = night,
                scalePct = scalePct,
            )
            val encoded = encodeModel(model)
            val widget = MeshPulseWidget()
            pulseIds.forEach { publish(context, manager, widget, it, encoded, forced) }
        }

        if (accountIds.isNotEmpty()) {
            val accounts = AccountManager.getAccounts(context).map {
                AccountRow(id = it.id, name = it.name, active = it.id == account.id)
            }
            val model = AccountsWidgetModel(
                title = res.getString(R.string.widget_accounts_title),
                running = running,
                statusHint = if (running) res.getString(R.string.widget_accounts_stop_to_switch) else "",
                refreshLabel = res.getString(R.string.widget_refresh),
                accounts = accounts,
                locale = locale,
                night = night,
                scalePct = scalePct,
            )
            val encoded = encodeModel(model)
            val widget = AccountSwitcherWidget()
            accountIds.forEach { publish(context, manager, widget, it, encoded, forced) }
        }

        if (pinnedIds.isNotEmpty()) {
            val allPeers = lastPeers
            val base = PinnedPeersWidgetModel(
                title = res.getString(R.string.widget_pinned_peers_title),
                emptyText = res.getString(R.string.widget_pinned_peers_empty),
                refreshLabel = res.getString(R.string.widget_refresh),
                copyLabel = res.getString(R.string.widget_pinned_peers_copy_ip),
                offlineLabel = res.getString(R.string.widget_offline),
                locale = locale,
                night = night,
                scalePct = scalePct,
            )
            val widget = PinnedPeersWidget()
            pinnedIds.forEach { id ->
                val config = readPinnedPeersConfig(context, id)
                val peerRows = pinnedPeerRows(allPeers, config.pinnedIds)
                val subtitle = if (config.pinnedIds.isEmpty()) {
                    res.getString(R.string.widget_pinned_peers_auto)
                } else {
                    res.getString(R.string.widget_pinned_peers_count_format, peerRows.size)
                }
                val model = base.copy(
                    subtitle = subtitle,
                    rows = peerRows,
                    pinnedIds = config.pinnedIds,
                )
                publish(context, manager, widget, id, encodeModel(model), forced)
            }
        }
    }

    /**
     * Compare-and-set: writes [encoded] and repaints only when the instance shows something
     * else — or when [force]d, or when this process has not painted it yet.
     */
    private suspend fun publish(
        context: Context,
        manager: GlanceAppWidgetManager,
        widget: GlanceAppWidget,
        id: GlanceId,
        encoded: String,
        force: Boolean,
    ) {
        val key = manager.getAppWidgetId(id)
        val shown = painted[key]
        if (!force && shown == encoded) return
        var repaint = force || shown == null
        updateAppWidgetState(context, WidgetStateDef, id) { prefs: Preferences ->
            // Handing back the same preferences writes nothing.
            if (prefs[WidgetStateKeys.MODEL] == encoded) prefs
            else {
                repaint = true
                prefs.toMutablePreferences().apply { this[WidgetStateKeys.MODEL] = encoded }
            }
        }
        if (repaint) widget.update(context, id)
        painted[key] = encoded
    }

    private suspend fun readConfig(context: Context, id: GlanceId): ExitWidgetConfig =
        decodeConfig(runCatching { getAppWidgetState(context, WidgetStateDef, id)[WidgetStateKeys.CONFIG] }.getOrNull())

    private suspend fun readProxyConfig(context: Context, id: GlanceId): ProxyWidgetConfig =
        decodeProxyConfig(runCatching { getAppWidgetState(context, WidgetStateDef, id)[WidgetStateKeys.CONFIG] }.getOrNull())

    private suspend fun readPinnedPeersConfig(context: Context, id: GlanceId): PinnedPeersWidgetConfig =
        decodePinnedPeersConfig(runCatching { getAppWidgetState(context, WidgetStateDef, id)[WidgetStateKeys.CONFIG] }.getOrNull())

    /** Stores an exit-node widget's configuration and repaints it with the choice. */
    internal suspend fun saveConfig(context: Context, appWidgetId: Int, config: ExitWidgetConfig) {
        val app = context.applicationContext
        val id = GlanceAppWidgetManager(app).getGlanceIdBy(appWidgetId)
        updateAppWidgetState(app, WidgetStateDef, id) { prefs: Preferences ->
            prefs.toMutablePreferences().apply { this[WidgetStateKeys.CONFIG] = encodeConfig(config) }
        }
        refresh(app)
    }

    /** Stores a proxy-info widget's configuration and repaints it with the choice. */
    internal suspend fun saveProxyConfig(context: Context, appWidgetId: Int, config: ProxyWidgetConfig) {
        val app = context.applicationContext
        val id = GlanceAppWidgetManager(app).getGlanceIdBy(appWidgetId)
        updateAppWidgetState(app, WidgetStateDef, id) { prefs: Preferences ->
            prefs.toMutablePreferences().apply { this[WidgetStateKeys.CONFIG] = encodeProxyConfig(config) }
        }
        refresh(app)
    }

    /** Stores a pinned-peers widget's configuration and repaints it with the choice. */
    internal suspend fun savePinnedPeersConfig(context: Context, appWidgetId: Int, config: PinnedPeersWidgetConfig) {
        val app = context.applicationContext
        val id = GlanceAppWidgetManager(app).getGlanceIdBy(appWidgetId)
        updateAppWidgetState(app, WidgetStateDef, id) { prefs: Preferences ->
            prefs.toMutablePreferences().apply { this[WidgetStateKeys.CONFIG] = encodePinnedPeersConfig(config) }
        }
        refresh(app)
    }

    /** Never write the shared snapshot outside the refresh pass or show another profile's peers. */
    internal suspend fun peerChoices(context: Context): List<PinnedPeerRow> {
        val account = AccountManager.activeId(context)
        if (!Appctr.isRunning()) return emptyList()
        val peers = readStatus()?.let(::toPinnedPeerRows) ?: lock.withLock {
            if (snapshotAccount == account) lastPeers else emptyList()
        }
        if (account != AccountManager.activeId(context)) return emptyList()
        return pinnedPeerRows(peers, emptyList(), limit = Int.MAX_VALUE)
    }

    /** A pinned-peers widget's configuration, for its configuration screen. */
    internal suspend fun loadPinnedPeersConfig(context: Context, appWidgetId: Int): PinnedPeersWidgetConfig =
        readPinnedPeersConfig(context.applicationContext, GlanceAppWidgetManager(context.applicationContext).getGlanceIdBy(appWidgetId))

    private fun toPinnedPeerRows(status: StatusResponse): List<PinnedPeerRow> =
        listablePeers(status).mapNotNull { peer ->
            val id = peer.id?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val ip = peer.tailscaleIPs?.firstOrNull { it.isNotBlank() && ':' !in it } ?: return@mapNotNull null
            val name = peerShortName(peer.hostName, peer.dnsName, ip)
            PinnedPeerRow(id = id, name = name, ip = ip, online = peer.online == true)
        }

    /**
     * The exit nodes a configuration screen offers, from the source the widget lists:
     * the daemon when this process is attached to one, otherwise the cache. Blocking.
     */
    internal fun exitNodeChoices(context: Context): List<ExitRow> {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("appctr_${AccountManager.getActiveAccount(app).id}", Context.MODE_PRIVATE)
        val attached = Appctr.isRunning()
        val status = if (attached) readStatus() else null
        val live = status?.let { liveExitNodes(it) }
        live?.let { ExitNodeCache.replace(prefs, it) }
        if (status != null) lastOnline = onlineById(status) else if (!attached) lastOnline = emptyMap()
        val online = lastOnline
        val options = exitNodeOptions(
            live, ExitNodeCache.read(prefs),
            prefs.getString("last_exit_node_id", "").orEmpty(), prefs.getString("last_exit_node_ip", "").orEmpty()
        )
        return exitRows(options, online, "", "", limit = Int.MAX_VALUE)
    }

    /** An exit-node widget's configuration, for its configuration screen. */
    internal suspend fun loadConfig(context: Context, appWidgetId: Int): ExitWidgetConfig =
        readConfig(context.applicationContext, GlanceAppWidgetManager(context.applicationContext).getGlanceIdBy(appWidgetId))

    /** A proxy-info widget's configuration, for its configuration screen. */
    internal suspend fun loadProxyConfig(context: Context, appWidgetId: Int): ProxyWidgetConfig =
        readProxyConfig(context.applicationContext, GlanceAppWidgetManager(context.applicationContext).getGlanceIdBy(appWidgetId))

    internal fun proxyModeRes(mode: ProxyWidgetMode): Int = when (mode) {
        ProxyWidgetMode.LOCAL -> R.string.widget_proxy_mode_local
        ProxyWidgetMode.LAN -> R.string.widget_proxy_mode_lan
        ProxyWidgetMode.TAILNET -> R.string.widget_proxy_mode_tailnet
    }

    private fun proxyUnavailableRes(reason: ProxyUnavailableReason): Int = when (reason) {
        ProxyUnavailableReason.DISABLED -> R.string.widget_proxy_unavailable_disabled
        ProxyUnavailableReason.LAN_DISABLED -> R.string.widget_proxy_unavailable_lan_disabled
        ProxyUnavailableReason.NO_LAN_IP -> R.string.widget_proxy_unavailable_no_lan_ip
        ProxyUnavailableReason.NO_TAILNET_IP -> R.string.widget_proxy_unavailable_no_tailnet_ip
        ProxyUnavailableReason.TAILNET_DISABLED -> R.string.widget_proxy_unavailable_tailnet_disabled
    }

    /** Which peers are online, by StableID; empty without a status. */
    private fun onlineById(status: StatusResponse?): Map<String, Boolean> =
        status?.peers?.values.orEmpty()
            .mapNotNull { p -> p.id?.takeIf { it.isNotEmpty() }?.let { it to (p.online == true) } }.toMap()

    /** Null on a failed read, so the cached exit nodes stay instead of an empty list replacing them. */
    private fun readStatus(): StatusResponse? = DaemonStatus.readOrNull()

    private fun statusRes(status: WidgetStatus): Int = when (status) {
        WidgetStatus.STOPPED -> R.string.status_stopped
        WidgetStatus.RUNNING -> R.string.status_running
        WidgetStatus.CONNECTED -> R.string.notif_connected
        WidgetStatus.CONNECTING -> R.string.notif_connecting
        WidgetStatus.STARTING -> R.string.main_status_starting
        WidgetStatus.STOPPING -> R.string.notif_stopping
        WidgetStatus.RESTARTING -> R.string.notif_restarting
        WidgetStatus.RECONNECTING -> R.string.notif_reconnecting
        WidgetStatus.WAITING_FOR_NETWORK -> R.string.notif_waiting_network
        WidgetStatus.DEGRADED -> R.string.main_status_degraded
        WidgetStatus.NEEDS_LOGIN -> R.string.main_status_needs_login
        WidgetStatus.AWAITING_APPROVAL -> R.string.notif_awaiting_approval
        WidgetStatus.OS_REFUSED -> R.string.coordinator_os_refused_short
        WidgetStatus.CONNECTION_LOST -> R.string.notif_connection_lost
        WidgetStatus.ROOT_FAILED -> R.string.notif_root_failed
    }
}
