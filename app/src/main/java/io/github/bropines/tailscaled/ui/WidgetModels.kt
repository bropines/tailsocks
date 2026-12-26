package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.core.AppJson
import io.github.bropines.tailscaled.core.CardState
import io.github.bropines.tailscaled.core.ExitNodeOption
import kotlinx.serialization.Serializable

// What the widgets draw, decided outside their composition. Each widget renders one model,
// stored as a string in its Glance state: every word already in the app's language, every
// decision taken. The serialized model is also the fingerprint: a refresh repaints an
// instance only when the string changed. The functions here are pure, for the unit tests.

/** Bumped whenever a model's shape changes: a model stored by another build is then rebuilt, not misread. */
internal const val WIDGET_SCHEMA = 6

/** How long a tapped Start/Stop shows as Starting…/Stopping… while the service has not caught up. */
internal const val PENDING_TOGGLE_MS = 15_000L

/** How a status reads at a glance: the colour of its dot and of the round toggle. */
enum class WidgetTone { ON, OFF, BUSY, WARN }

/** What the service widget says about the connection; the words are those of the status card. */
enum class WidgetStatus(val tone: WidgetTone) {
    STOPPED(WidgetTone.OFF),
    /** Alive, with nothing more known: a Root Mode daemon this process is not attached to. */
    RUNNING(WidgetTone.ON),
    CONNECTED(WidgetTone.ON),
    CONNECTING(WidgetTone.BUSY),
    STARTING(WidgetTone.BUSY),
    STOPPING(WidgetTone.BUSY),
    RESTARTING(WidgetTone.BUSY),
    RECONNECTING(WidgetTone.BUSY),
    WAITING_FOR_NETWORK(WidgetTone.BUSY),
    DEGRADED(WidgetTone.WARN),
    NEEDS_LOGIN(WidgetTone.WARN),
    AWAITING_APPROVAL(WidgetTone.WARN),
    OS_REFUSED(WidgetTone.WARN),
    CONNECTION_LOST(WidgetTone.WARN),
    ROOT_FAILED(WidgetTone.WARN),
}

/** A Start or Stop tapped on a widget, shown until the service gets there or [until] passes. */
@Serializable
data class PendingToggle(val target: Boolean, val until: Long)

/** The pending toggle still worth showing: none once reality matches it or its time is up. */
internal fun nextPending(stored: PendingToggle?, running: Boolean, now: Long): PendingToggle? =
    stored?.takeIf { it.target != running && now < it.until }

/**
 * What a tap on the toggle asks for: the opposite of what is happening — a start under way
 * counts as on — read when tapped, never what an older render of the widget showed.
 */
internal fun toggleTarget(running: Boolean, pending: PendingToggle?): Boolean = !(pending?.target ?: running)

/**
 * The status line. A tap's pending move wins; then the service's own moves on the card
 * (starting, restarting, stopping…), which hold while the daemon is down; then stopped;
 * then what the card read from the daemon; and with no service holding a card, the backend
 * state as the daemon reports it.
 */
internal fun widgetStatus(running: Boolean, pending: PendingToggle?, card: CardState?, backendState: String): WidgetStatus {
    pending?.let { return if (it.target) WidgetStatus.STARTING else WidgetStatus.STOPPING }
    when (card) {
        CardState.STARTING -> return WidgetStatus.STARTING
        CardState.STOPPING -> return WidgetStatus.STOPPING
        CardState.RESTARTING -> return WidgetStatus.RESTARTING
        CardState.RECONNECTING -> return WidgetStatus.RECONNECTING
        CardState.WAITING_FOR_NETWORK -> return WidgetStatus.WAITING_FOR_NETWORK
        CardState.CONNECTION_LOST -> return WidgetStatus.CONNECTION_LOST
        CardState.ROOT_FAILED -> return WidgetStatus.ROOT_FAILED
        else -> Unit
    }
    if (!running) return WidgetStatus.STOPPED
    return when (card) {
        CardState.CONNECTED -> WidgetStatus.CONNECTED
        CardState.CONNECTING -> WidgetStatus.CONNECTING
        CardState.DEGRADED -> WidgetStatus.DEGRADED
        CardState.NEEDS_LOGIN -> WidgetStatus.NEEDS_LOGIN
        CardState.AWAITING_APPROVAL -> WidgetStatus.AWAITING_APPROVAL
        CardState.OS_REFUSED -> WidgetStatus.OS_REFUSED
        else -> when (backendState) {
            "Running" -> WidgetStatus.CONNECTED
            "NeedsLogin" -> WidgetStatus.NEEDS_LOGIN
            "NeedsMachineAuth" -> WidgetStatus.AWAITING_APPROVAL
            "Starting", "NoState" -> WidgetStatus.CONNECTING
            else -> WidgetStatus.RUNNING
        }
    }
}

/** The exit nodes to list: the daemon's when it answered, else the cache, else the last node in use. */
internal fun exitNodeOptions(live: List<ExitNodeOption>?, cached: List<ExitNodeOption>, lastId: String, lastIp: String): List<ExitNodeOption> =
    live ?: cached.ifEmpty {
        if (lastId.isNotEmpty() && lastIp.isNotEmpty()) listOf(ExitNodeOption(lastId, lastIp, lastIp)) else emptyList()
    }

/** One exit node on the widget. [online] is null when only the cache knows the node. */
@Serializable
data class ExitRow(val id: String, val ip: String, val name: String, val selected: Boolean, val online: Boolean? = null)

/** How many rows a model keeps; the widget scrolls through them. */
internal const val EXIT_ROWS_MAX = 30

/**
 * The rows, selected first, then the online ones, then by name; at most [limit]. The selected
 * node is matched by StableID, by address only while no ID is stored; one that no list knows
 * still gets its row, so the widget never hides where traffic goes. Entries without an ID
 * cannot be selected and are not listed.
 */
internal fun exitRows(
    options: List<ExitNodeOption>,
    online: Map<String, Boolean>,
    selectedId: String,
    selectedIp: String,
    limit: Int = EXIT_ROWS_MAX,
): List<ExitRow> {
    fun isSelected(o: ExitNodeOption) =
        if (selectedId.isNotEmpty()) o.id == selectedId else selectedIp.isNotEmpty() && o.ip == selectedIp
    val rows = options.filter { it.id.isNotEmpty() && it.ip.isNotEmpty() }
        .distinctBy { it.id }
        .map { ExitRow(it.id, it.ip, it.name.ifEmpty { it.ip }, isSelected(it), online[it.id]) }
        .toMutableList()
    if (rows.none { it.selected } && selectedId.isNotEmpty() && selectedIp.isNotEmpty()) {
        rows += ExitRow(selectedId, selectedIp, selectedIp, selected = true)
    }
    return rows.sortedWith(
        compareByDescending<ExitRow> { it.selected }
            .thenByDescending { it.online == true }
            .thenBy { it.name.lowercase() }
            .thenBy { it.ip }
    ).take(limit)
}

/**
 * One exit-node widget's own choice (its configuration screen): the nodes it lists, by
 * StableID in the order chosen, and whether it offers "Best". No favourites: every node.
 */
@Serializable
data class ExitWidgetConfig(val favourites: List<String> = emptyList(), val showBest: Boolean = true)

/**
 * The rows one instance shows. Without favourites, [all] as ordered by [exitRows]. With them,
 * the favourites in the order chosen — a node gone from the tailnet is skipped, not forgotten,
 * so it returns with its StableID — and the selected node ahead of them when it is not one,
 * so the widget never hides where traffic goes.
 */
internal fun instanceRows(all: List<ExitRow>, favourites: List<String>, limit: Int = EXIT_ROWS_MAX): List<ExitRow> {
    if (favourites.isEmpty()) return all.take(limit)
    val byId = all.associateBy { it.id }
    val chosen = favourites.distinct().mapNotNull { byId[it] }
    val selected = all.firstOrNull { it.selected }?.takeIf { s -> chosen.none { it.id == s.id } }
    return (listOfNotNull(selected) + chosen).take(limit)
}

/** The selected exit node's name for a label: its row's name, else its address; "" with none selected. */
internal fun selectedExitName(rows: List<ExitRow>, selectedIp: String): String =
    rows.firstOrNull { it.selected }?.name ?: selectedIp

/** The first IPv4 address in the bridge's comma-separated list, or "". */
internal fun firstIpv4(ips: String): String =
    ips.split(',').map { it.trim() }.firstOrNull { it.isNotEmpty() && ':' !in it }.orEmpty()

/** The service widget, everything it draws. */
@Serializable
data class ServiceWidgetModel(
    val schema: Int = WIDGET_SCHEMA,
    /** What the toggle shows as happening: running, or the target of a pending tap. */
    val on: Boolean = false,
    val status: WidgetStatus = WidgetStatus.STOPPED,
    val statusText: String = "",
    val profile: String = "",
    /** Exit name while an exit node is selected, otherwise "". */
    val exitLabel: String = "",
    /** The node's tailnet IPv4 while connected, otherwise "". */
    val tailnetIp: String = "",
    val toggleLabel: String = "",
    val refreshLabel: String = "",
    val copyLabel: String = "",
    val locale: String = "",
    /** Below Android 12 the colours are resolved here, not by the launcher: the night mode is part of the picture. */
    val night: Boolean? = null,
    val scalePct: Int = 100,
)

/** The exit-node widget, everything it draws. */
@Serializable
data class ExitWidgetModel(
    val schema: Int = WIDGET_SCHEMA,
    /** A stale tap must never disable automation or change the exit on another account. */
    val accountId: String = "",
    val title: String = "",
    /** Exit label or "Not active". */
    val compactSubtitle: String = "",
    val subtitle: String = "",
    val active: Boolean = false,
    val directLabel: String = "",
    /** "Best exit node", or "" while no node is known. */
    val bestLabel: String = "",
    val emptyText: String = "",
    val refreshLabel: String = "",
    /** The word after an offline node's address. */
    val offlineLabel: String = "",
    val rows: List<ExitRow> = emptyList(),
    /** This instance's favourites, part of the picture: a new choice repaints at once. */
    val favourites: List<String> = emptyList(),
    val locale: String = "",
    val night: Boolean? = null,
    val scalePct: Int = 100,
)

/** A widget's display mode for [ProxyInfoWidget]: loopback, LAN/Wi-Fi, or Tailnet IP. */
@Serializable
enum class ProxyWidgetMode { LOCAL, LAN, TAILNET }

/**
 * One proxy-info widget's own choice (its configuration screen): which address
 * mode it displays and whether it shows a compact power toggle.
 */
@Serializable
data class ProxyWidgetConfig(
    val mode: ProxyWidgetMode = ProxyWidgetMode.LOCAL,
    val showToggle: Boolean = false,
)

/** Why a proxy endpoint cannot be shown/copied right now. */
enum class ProxyUnavailableReason {
    DISABLED,
    LAN_DISABLED,
    NO_LAN_IP,
    NO_TAILNET_IP,
    TAILNET_DISABLED,
}

/** Resolved SOCKS5 endpoint for a given [ProxyWidgetMode]. */
data class ProxyEndpoint(
    val ip: String = "",
    val port: String = "",
    val hostPort: String = "",
    val available: Boolean = false,
    val reason: ProxyUnavailableReason? = null,
)

/**
 * Resolves the SOCKS5 proxy address to display and copy for [mode].
 * Pure helper so the unit tests can verify every branch without Android services.
 */
internal fun resolveProxyEndpoint(
    mode: ProxyWidgetMode,
    configuredSocks5: String,
    lanAccessEnabled: Boolean,
    lanIp: String?,
    tailnetIp: String,
    tailnetReachable: Boolean = false,
): ProxyEndpoint {
    val trimmed = configuredSocks5.trim()
    val portNum = if (trimmed.isEmpty()) null else io.github.bropines.tailscaled.core.NetAddr.port(trimmed)
    if (portNum == null || portNum !in 1..65535) {
        return ProxyEndpoint(reason = ProxyUnavailableReason.DISABLED)
    }
    val port = portNum.toString()
    return when (mode) {
        ProxyWidgetMode.LOCAL -> {
            val ip = io.github.bropines.tailscaled.core.NetAddr.dialableHost(trimmed)
            ProxyEndpoint(ip = ip, port = port, hostPort = "${copyUriHost(ip)}:$port", available = true)
        }
        ProxyWidgetMode.LAN -> when {
            !lanAccessEnabled -> ProxyEndpoint(port = port, reason = ProxyUnavailableReason.LAN_DISABLED)
            lanIp.isNullOrBlank() -> ProxyEndpoint(port = port, reason = ProxyUnavailableReason.NO_LAN_IP)
            else -> {
                val ip = lanIp.trim()
                ProxyEndpoint(ip = ip, port = port, hostPort = "${copyUriHost(ip)}:$port", available = true)
            }
        }
        ProxyWidgetMode.TAILNET -> when {
            tailnetIp.isBlank() -> ProxyEndpoint(port = port, reason = ProxyUnavailableReason.NO_TAILNET_IP)
            !tailnetReachable -> ProxyEndpoint(port = port, reason = ProxyUnavailableReason.TAILNET_DISABLED)
            else -> {
                val ip = tailnetIp.trim()
                ProxyEndpoint(ip = ip, port = port, hostPort = "${copyUriHost(ip)}:$port", available = true)
            }
        }
    }
}

/** The proxy-info widget, everything it draws. */
@Serializable
data class ProxyWidgetModel(
    val accountId: String = "",
    val schema: Int = WIDGET_SCHEMA,
    val mode: ProxyWidgetMode = ProxyWidgetMode.LOCAL,
    val modeBadge: String = "",
    val title: String = "SOCKS5",
    val ip: String = "",
    val port: String = "",
    val hostPort: String = "",
    val available: Boolean = false,
    val emptyText: String = "",
    val copyIpLabel: String = "",
    val copyPortLabel: String = "",
    val copyAllLabel: String = "",
    val copyLinkLabel: String = "",
    val qrLabel: String = "",
    val refreshLabel: String = "",
    val showToggle: Boolean = false,
    val on: Boolean = false,
    val status: WidgetStatus = WidgetStatus.STOPPED,
    val statusText: String = "",
    val toggleLabel: String = "",
    val locale: String = "",
    val night: Boolean? = null,
    val scalePct: Int = 100,
)

/** Builds the SagerNet SOCKS5 share link without persisting credentials in widget state. */
internal fun buildProxySagerLink(endpoint: String, user: String, pass: String, account: String): String =
    sagerLink(endpoint, user, pass, account)

/** The mesh-pulse widget, everything it draws. */
@Serializable
data class PulseWidgetModel(
    val schema: Int = WIDGET_SCHEMA,
    val on: Boolean = false,
    val status: WidgetStatus = WidgetStatus.STOPPED,
    val statusText: String = "",
    val title: String = "Tailnet",
    val online: Int = 0,
    val total: Int = 0,
    val peersText: String = "",
    val relay: String = "",
    val relayLabel: String = "",
    val tailnetIp: String = "",
    val refreshLabel: String = "",
    val copyLabel: String = "",
    val locale: String = "",
    val night: Boolean? = null,
    val scalePct: Int = 100,
)

/** One saved profile row on [AccountSwitcherWidget]. */
@Serializable
data class AccountRow(val id: String, val name: String, val active: Boolean)

/** The account-switcher widget, everything it draws. */
@Serializable
data class AccountsWidgetModel(
    val schema: Int = WIDGET_SCHEMA,
    val title: String = "Accounts",
    val running: Boolean = false,
    val statusHint: String = "",
    val refreshLabel: String = "",
    val accounts: List<AccountRow> = emptyList(),
    val locale: String = "",
    val night: Boolean? = null,
    val scalePct: Int = 100,
)

/** Maximum rows stored in [PinnedPeersWidgetModel]; the widget scrolls through them. */
internal const val PINNED_PEERS_MAX = 20

/** One peer row on [PinnedPeersWidget]. */
@Serializable
data class PinnedPeerRow(val id: String, val name: String, val ip: String, val online: Boolean)

/** One pinned-peers widget's own choice (its configuration screen). */
@Serializable
data class PinnedPeersWidgetConfig(val pinnedIds: List<String> = emptyList())

/** Short display name for a peer row: hostname, else first DNS label, else IP. */
internal fun peerShortName(hostName: String?, dnsName: String?, ip: String): String {
    val host = hostName?.trim().orEmpty()
    if (host.isNotEmpty()) return host
    val dns = dnsName?.trim()?.trimEnd('.').orEmpty()
    if (dns.isNotEmpty()) return dns.substringBefore('.')
    return ip
}

/**
 * Selects rows for [PinnedPeersWidget].
 * - With [pinnedIds]: keeps pinned peers in the user's chosen order (skipping missing ones).
 * - Without [pinnedIds]: shows top online peers first, then offline, sorted by name then IP.
 */
internal fun pinnedPeerRows(
    candidates: List<PinnedPeerRow>,
    pinnedIds: List<String>,
    limit: Int = PINNED_PEERS_MAX,
): List<PinnedPeerRow> {
    val valid = candidates.filter { it.id.isNotEmpty() && it.ip.isNotEmpty() }.distinctBy { it.id }
    if (pinnedIds.isNotEmpty()) {
        val byId = valid.associateBy { it.id }
        return pinnedIds.distinct().mapNotNull { byId[it] }.take(limit)
    }
    return valid.sortedWith(
        compareByDescending<PinnedPeerRow> { it.online }
            .thenBy { it.name.lowercase() }
            .thenBy { it.ip }
    ).take(limit)
}

/** The pinned-peers widget, everything it draws. */
@Serializable
data class PinnedPeersWidgetModel(
    val schema: Int = WIDGET_SCHEMA,
    val title: String = "Pinned peers",
    val subtitle: String = "",
    val emptyText: String = "",
    val refreshLabel: String = "",
    val copyLabel: String = "",
    val offlineLabel: String = "",
    val rows: List<PinnedPeerRow> = emptyList(),
    val pinnedIds: List<String> = emptyList(),
    val locale: String = "",
    val night: Boolean? = null,
    val scalePct: Int = 100,
)

internal fun encodeModel(model: ServiceWidgetModel): String = AppJson.encodeToString(ServiceWidgetModel.serializer(), model)
internal fun encodeModel(model: ExitWidgetModel): String = AppJson.encodeToString(ExitWidgetModel.serializer(), model)
internal fun encodeModel(model: ProxyWidgetModel): String = AppJson.encodeToString(ProxyWidgetModel.serializer(), model)
internal fun encodeModel(model: PulseWidgetModel): String = AppJson.encodeToString(PulseWidgetModel.serializer(), model)
internal fun encodeModel(model: AccountsWidgetModel): String = AppJson.encodeToString(AccountsWidgetModel.serializer(), model)
internal fun encodeModel(model: PinnedPeersWidgetModel): String = AppJson.encodeToString(PinnedPeersWidgetModel.serializer(), model)

internal fun encodeConfig(config: ExitWidgetConfig): String = AppJson.encodeToString(ExitWidgetConfig.serializer(), config)
internal fun encodeProxyConfig(config: ProxyWidgetConfig): String = AppJson.encodeToString(ProxyWidgetConfig.serializer(), config)
internal fun encodePinnedPeersConfig(config: PinnedPeersWidgetConfig): String =
    AppJson.encodeToString(PinnedPeersWidgetConfig.serializer(), config)

/** A stored configuration; the default (every node, with Best) when there is none. */
internal fun decodeConfig(encoded: String?): ExitWidgetConfig =
    encoded?.let { runCatching { AppJson.decodeFromString(ExitWidgetConfig.serializer(), it) }.getOrNull() } ?: ExitWidgetConfig()

/** A stored proxy widget configuration; the default (Local, no power toggle) when there is none. */
internal fun decodeProxyConfig(encoded: String?): ProxyWidgetConfig =
    encoded?.let { runCatching { AppJson.decodeFromString(ProxyWidgetConfig.serializer(), it) }.getOrNull() } ?: ProxyWidgetConfig()

/** A stored pinned-peers widget configuration; the default (top online peers) when there is none. */
internal fun decodePinnedPeersConfig(encoded: String?): PinnedPeersWidgetConfig =
    encoded?.let { runCatching { AppJson.decodeFromString(PinnedPeersWidgetConfig.serializer(), it) }.getOrNull() } ?: PinnedPeersWidgetConfig()

/** The stored service model, or null when there is none or another build stored it. */
internal fun decodeServiceModel(encoded: String?): ServiceWidgetModel? =
    encoded?.let { runCatching { AppJson.decodeFromString(ServiceWidgetModel.serializer(), it) }.getOrNull() }
        ?.takeIf { it.schema == WIDGET_SCHEMA }

/** The stored exit-node model, or null when there is none or another build stored it. */
internal fun decodeExitModel(encoded: String?): ExitWidgetModel? =
    encoded?.let { runCatching { AppJson.decodeFromString(ExitWidgetModel.serializer(), it) }.getOrNull() }
        ?.takeIf { it.schema == WIDGET_SCHEMA }

/** The stored proxy-info model, or null when there is none or another build stored it. */
internal fun decodeProxyModel(encoded: String?): ProxyWidgetModel? =
    encoded?.let { runCatching { AppJson.decodeFromString(ProxyWidgetModel.serializer(), it) }.getOrNull() }
        ?.takeIf { it.schema == WIDGET_SCHEMA }

/** The stored mesh-pulse model, or null when there is none or another build stored it. */
internal fun decodePulseModel(encoded: String?): PulseWidgetModel? =
    encoded?.let { runCatching { AppJson.decodeFromString(PulseWidgetModel.serializer(), it) }.getOrNull() }
        ?.takeIf { it.schema == WIDGET_SCHEMA }

/** The stored account-switcher model, or null when there is none or another build stored it. */
internal fun decodeAccountsModel(encoded: String?): AccountsWidgetModel? =
    encoded?.let { runCatching { AppJson.decodeFromString(AccountsWidgetModel.serializer(), it) }.getOrNull() }
        ?.takeIf { it.schema == WIDGET_SCHEMA }

/** The stored pinned-peers model, or null when there is none or another build stored it. */
internal fun decodePinnedPeersModel(encoded: String?): PinnedPeersWidgetModel? =
    encoded?.let { runCatching { AppJson.decodeFromString(PinnedPeersWidgetModel.serializer(), it) }.getOrNull() }
        ?.takeIf { it.schema == WIDGET_SCHEMA }
