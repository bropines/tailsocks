package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.core.CardState
import io.github.bropines.tailscaled.core.ExitNodeOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The widgets' decisions, taken outside their composition (WidgetModels.kt). */
class WidgetModelsTest {

    // --- The pending toggle ---

    @Test
    fun pendingHoldsUntilRealityMatches() {
        val starting = PendingToggle(target = true, until = 1_000)
        assertEquals(starting, nextPending(starting, running = false, now = 500))
        assertNull(nextPending(starting, running = true, now = 500))
    }

    @Test
    fun pendingEndsAtItsDeadline() {
        val stopping = PendingToggle(target = false, until = 1_000)
        assertEquals(stopping, nextPending(stopping, running = true, now = 999))
        assertNull(nextPending(stopping, running = true, now = 1_000))
        assertNull(nextPending(null, running = true, now = 0))
    }

    @Test
    fun toggleActsOnWhatIsHappening() {
        assertTrue(toggleTarget(running = false, pending = null))
        assertFalse(toggleTarget(running = true, pending = null))
        // A start under way counts as on: the second tap stops it.
        assertFalse(toggleTarget(running = false, pending = PendingToggle(true, 0)))
        assertTrue(toggleTarget(running = true, pending = PendingToggle(false, 0)))
    }

    // --- The status line ---

    @Test
    fun pendingMoveWinsOverEverything() {
        assertEquals(WidgetStatus.STARTING, widgetStatus(false, PendingToggle(true, 0), null, ""))
        assertEquals(WidgetStatus.STOPPING, widgetStatus(true, PendingToggle(false, 0), CardState.CONNECTED, "Running"))
    }

    @Test
    fun serviceMovesHoldWhileTheDaemonIsDown() {
        assertEquals(WidgetStatus.STOPPING, widgetStatus(false, null, CardState.STOPPING, ""))
        assertEquals(WidgetStatus.RECONNECTING, widgetStatus(false, null, CardState.RECONNECTING, ""))
        assertEquals(WidgetStatus.CONNECTION_LOST, widgetStatus(false, null, CardState.CONNECTION_LOST, ""))
    }

    @Test
    fun daemonStatesNeedARunningDaemon() {
        assertEquals(WidgetStatus.STOPPED, widgetStatus(false, null, CardState.CONNECTED, ""))
        assertEquals(WidgetStatus.STOPPED, widgetStatus(false, null, null, ""))
        assertEquals(WidgetStatus.CONNECTED, widgetStatus(true, null, CardState.CONNECTED, ""))
        assertEquals(WidgetStatus.NEEDS_LOGIN, widgetStatus(true, null, CardState.NEEDS_LOGIN, ""))
        assertEquals(WidgetStatus.DEGRADED, widgetStatus(true, null, CardState.DEGRADED, ""))
    }

    @Test
    fun withoutACardTheBackendStateDecides() {
        assertEquals(WidgetStatus.CONNECTED, widgetStatus(true, null, null, "Running"))
        assertEquals(WidgetStatus.NEEDS_LOGIN, widgetStatus(true, null, null, "NeedsLogin"))
        assertEquals(WidgetStatus.AWAITING_APPROVAL, widgetStatus(true, null, null, "NeedsMachineAuth"))
        assertEquals(WidgetStatus.CONNECTING, widgetStatus(true, null, null, "Starting"))
        // A Root Mode daemon this process is not attached to: alive, nothing more known.
        assertEquals(WidgetStatus.RUNNING, widgetStatus(true, null, null, ""))
    }

    // --- The exit nodes ---

    private val a = ExitNodeOption("idA", "100.64.0.1", "alpha")
    private val b = ExitNodeOption("idB", "100.64.0.2", "Bravo")
    private val c = ExitNodeOption("idC", "100.64.0.3", "charlie")

    @Test
    fun liveListReplacesTheCache() {
        assertEquals(listOf(b), exitNodeOptions(listOf(b), listOf(a, c), "idA", "100.64.0.1"))
        // An empty live list means the tailnet has none: the cache does not come back.
        assertEquals(emptyList<ExitNodeOption>(), exitNodeOptions(emptyList(), listOf(a), "", ""))
    }

    @Test
    fun cacheThenLastNodeWhenTheDaemonIsSilent() {
        assertEquals(listOf(a, c), exitNodeOptions(null, listOf(a, c), "", ""))
        assertEquals(listOf(ExitNodeOption("idL", "100.64.0.9", "100.64.0.9")), exitNodeOptions(null, emptyList(), "idL", "100.64.0.9"))
        // A last node without its ID cannot be selected, so it is not offered.
        assertEquals(emptyList<ExitNodeOption>(), exitNodeOptions(null, emptyList(), "", "100.64.0.9"))
    }

    @Test
    fun rowsSelectedFirstThenOnlineThenByName() {
        val rows = exitRows(listOf(c, b, a), mapOf("idA" to false, "idB" to false, "idC" to true), selectedId = "idB", selectedIp = "100.64.0.2")
        assertEquals(listOf("idB", "idC", "idA"), rows.map { it.id })
        assertTrue(rows[0].selected)
        assertEquals(1, rows.count { it.selected })
        assertEquals(false, rows[2].online)
    }

    @Test
    fun namesSortWithoutRegardToCase() {
        val rows = exitRows(listOf(c, b, a), emptyMap(), "", "")
        assertEquals(listOf("alpha", "Bravo", "charlie"), rows.map { it.name })
        assertNull(rows[0].online)
    }

    @Test
    fun selectedByIdBeforeAddress() {
        // Another node now holds the stored address: the ID decides.
        val moved = ExitNodeOption("idX", "100.64.0.2", "xray")
        val rows = exitRows(listOf(moved, b), emptyMap(), selectedId = "idB", selectedIp = "100.64.0.2")
        assertEquals(listOf("idB"), rows.filter { it.selected }.map { it.id })
        // With no ID stored, the address is all there is.
        assertEquals(listOf("idB"), exitRows(listOf(a, b), emptyMap(), "", "100.64.0.2").filter { it.selected }.map { it.id })
    }

    @Test
    fun unknownSelectedNodeStillGetsItsRow() {
        val rows = exitRows(listOf(a), emptyMap(), selectedId = "idGone", selectedIp = "100.64.0.7")
        assertEquals(ExitRow("idGone", "100.64.0.7", "100.64.0.7", selected = true), rows.first())
        assertEquals("100.64.0.7", selectedExitName(rows, "100.64.0.7"))
    }

    @Test
    fun entriesWithoutAnIdAreNeverListed() {
        val rows = exitRows(listOf(ExitNodeOption("", "100.64.0.5", "ghost"), a, a.copy(name = "dup")), emptyMap(), "", "")
        assertEquals(listOf("idA"), rows.map { it.id })
    }

    @Test
    fun rowsAreCapped() {
        val many = (1..40).map { ExitNodeOption("id$it", "100.64.1.$it", "node%02d".format(it)) }
        val rows = exitRows(many, emptyMap(), selectedId = "id17", selectedIp = "100.64.1.17")
        assertEquals(EXIT_ROWS_MAX, rows.size)
        assertEquals("id17", rows.first().id)
        assertEquals(3, exitRows(many, emptyMap(), "", "", limit = 3).size)
    }

    @Test
    fun selectedNameComesFromTheRow() {
        val rows = exitRows(listOf(a, b), emptyMap(), "idB", "100.64.0.2")
        assertEquals("Bravo", selectedExitName(rows, "100.64.0.2"))
        assertEquals("", selectedExitName(exitRows(listOf(a), emptyMap(), "", ""), ""))
    }

    @Test
    fun firstIpv4SkipsIpv6() {
        assertEquals("100.101.102.103", firstIpv4("fd7a:115c:a1e0::1,100.101.102.103"))
        assertEquals("100.1.2.3", firstIpv4(" 100.1.2.3 , fd7a::2"))
        assertEquals("", firstIpv4("fd7a::1"))
        assertEquals("", firstIpv4(""))
    }

    // --- The fingerprint ---

    private fun service(status: WidgetStatus = WidgetStatus.CONNECTED, text: String = "Connected") = ServiceWidgetModel(
        on = true, status = status, statusText = text, profile = "Home", exitLabel = "Exit: alpha",
        tailnetIp = "100.64.0.10", toggleLabel = "Stop", refreshLabel = "Refresh", copyLabel = "Copy", locale = "en"
    )

    @Test
    fun equalModelsGiveEqualFingerprints() {
        assertEquals(encodeModel(service()), encodeModel(service()))
        assertNotEquals(encodeModel(service()), encodeModel(service(WidgetStatus.CONNECTING, "Connecting…")))
        // The same state in another language is another picture.
        assertNotEquals(encodeModel(service()), encodeModel(service(text = "Подключено")))
    }

    @Test
    fun modelsSurviveTheirStore() {
        assertEquals(service(), decodeServiceModel(encodeModel(service())))
        val exit = ExitWidgetModel(accountId = "first", title = "Exit node", subtitle = "Not active", rows = exitRows(listOf(a, b), emptyMap(), "", ""))
        assertEquals(exit, decodeExitModel(encodeModel(exit)))
        // Even identical rows need fresh actions when the account changes.
        assertTrue(encodeModel(exit) != encodeModel(exit.copy(accountId = "second")))
    }

    @Test
    fun anotherBuildsModelIsRebuilt() {
        assertNull(decodeServiceModel(null))
        assertNull(decodeServiceModel("not json"))
        assertNull(decodeServiceModel(encodeModel(service().copy(schema = WIDGET_SCHEMA + 1))))
        assertNull(decodeExitModel(encodeModel(ExitWidgetModel(schema = 0))))
        assertNull(decodeProxyModel(encodeModel(ProxyWidgetModel(schema = WIDGET_SCHEMA + 1))))
    }

    // --- Proxy info widget ---

    private fun proxyModel(
        mode: ProxyWidgetMode = ProxyWidgetMode.LOCAL,
        hostPort: String = "127.0.0.1:48115",
        available: Boolean = true,
        showToggle: Boolean = false,
    ) = ProxyWidgetModel(
        mode = mode,
        modeBadge = mode.name,
        title = "SOCKS5",
        ip = hostPort.substringBefore(':'),
        port = hostPort.substringAfter(':', ""),
        hostPort = hostPort,
        available = available,
        showToggle = showToggle,
        copyIpLabel = "IP",
        copyPortLabel = "Port",
        copyAllLabel = "IP:Port",
        refreshLabel = "Refresh",
        locale = "en"
    )

    @Test
    fun proxyConfigSurvivesRoundTripAndDefaultsSafely() {
        assertEquals(ProxyWidgetConfig(), decodeProxyConfig(null))
        assertEquals(ProxyWidgetConfig(), decodeProxyConfig("not json"))
        val custom = ProxyWidgetConfig(mode = ProxyWidgetMode.LAN, showToggle = true)
        assertEquals(custom, decodeProxyConfig(encodeProxyConfig(custom)))
    }

    @Test
    fun proxyModelSurvivesRoundTripAndFingerprintTracksChanges() {
        val local = proxyModel()
        assertEquals(local, decodeProxyModel(encodeModel(local)))
        assertEquals(encodeModel(local), encodeModel(proxyModel()))
        assertNotEquals(encodeModel(local), encodeModel(proxyModel(mode = ProxyWidgetMode.LAN, hostPort = "192.168.1.10:48115")))
        assertNotEquals(encodeModel(local), encodeModel(proxyModel(showToggle = true)))
        assertNull(decodeProxyModel(null))
        assertNull(decodeProxyModel("bad json"))
    }

    @Test
    fun resolveProxyLocalCollapsesWildcardToLoopback() {
        val ep = resolveProxyEndpoint(
            mode = ProxyWidgetMode.LOCAL,
            configuredSocks5 = "0.0.0.0:1080",
            lanAccessEnabled = true,
            lanIp = "192.168.1.20",
            tailnetIp = "100.64.0.5",
            tailnetReachable = true
        )
        assertTrue(ep.available)
        assertEquals("127.0.0.1", ep.ip)
        assertEquals("1080", ep.port)
        assertEquals("127.0.0.1:1080", ep.hostPort)
        assertNull(ep.reason)
    }

    @Test
    fun resolveProxyBracketsIpv6Endpoints() {
        val local = resolveProxyEndpoint(ProxyWidgetMode.LOCAL, "[::1]:48115", false, null, "")
        assertTrue(local.available)
        assertEquals("::1", local.ip)
        assertEquals("48115", local.port)
        assertEquals("[::1]:48115", local.hostPort)
        assertEquals("socks5://[::1]:48115#TAILSCALE%20%28Home%29", buildProxySagerLink(local.hostPort, "", "", "Home"))

        val lan = resolveProxyEndpoint(ProxyWidgetMode.LAN, "127.0.0.1:48115", true, "fe80::1", "")
        assertTrue(lan.available)
        assertEquals("fe80::1", lan.ip)
        assertEquals("[fe80::1]:48115", lan.hostPort)

        val tailnet = resolveProxyEndpoint(ProxyWidgetMode.TAILNET, "127.0.0.1:48115", false, null, "fd7a:115c:a1e0::1", tailnetReachable = true)
        assertTrue(tailnet.available)
        assertEquals("fd7a:115c:a1e0::1", tailnet.ip)
        assertEquals("[fd7a:115c:a1e0::1]:48115", tailnet.hostPort)
    }

    @Test
    fun resolveProxyLanRequiresEnabledAndIp() {
        val disabled = resolveProxyEndpoint(ProxyWidgetMode.LAN, "127.0.0.1:48115", false, "192.168.1.20", "")
        assertFalse(disabled.available)
        assertEquals(ProxyUnavailableReason.LAN_DISABLED, disabled.reason)

        val noIp = resolveProxyEndpoint(ProxyWidgetMode.LAN, "127.0.0.1:48115", true, null, "")
        assertFalse(noIp.available)
        assertEquals(ProxyUnavailableReason.NO_LAN_IP, noIp.reason)

        val ok = resolveProxyEndpoint(ProxyWidgetMode.LAN, "127.0.0.1:48115", true, "192.168.1.20", "")
        assertTrue(ok.available)
        assertEquals("192.168.1.20", ok.ip)
        assertEquals("48115", ok.port)
        assertEquals("192.168.1.20:48115", ok.hostPort)
    }

    @Test
    fun resolveProxyTailnetAndDisabledSocks() {
        val off = resolveProxyEndpoint(ProxyWidgetMode.LOCAL, "", false, null, "")
        assertFalse(off.available)
        assertEquals(ProxyUnavailableReason.DISABLED, off.reason)

        val noTailnet = resolveProxyEndpoint(ProxyWidgetMode.TAILNET, "127.0.0.1:48115", false, null, "", tailnetReachable = true)
        assertFalse(noTailnet.available)
        assertEquals(ProxyUnavailableReason.NO_TAILNET_IP, noTailnet.reason)

        val blocked = resolveProxyEndpoint(ProxyWidgetMode.TAILNET, "127.0.0.1:48115", false, null, "100.64.0.5", tailnetReachable = false)
        assertFalse(blocked.available)
        assertEquals(ProxyUnavailableReason.TAILNET_DISABLED, blocked.reason)

        val ok = resolveProxyEndpoint(ProxyWidgetMode.TAILNET, "127.0.0.1:48115", false, null, "100.64.0.5", tailnetReachable = true)
        assertTrue(ok.available)
        assertEquals("100.64.0.5:48115", ok.hostPort)
    }

    @Test
    fun buildProxySagerLinkEncodesCredentialsAndAccount() {
        val noAuth = buildProxySagerLink("127.0.0.1:48115", "", "", "Home")
        assertEquals("socks5://127.0.0.1:48115#TAILSCALE%20%28Home%29", noAuth)

        val withAuth = buildProxySagerLink("192.168.1.10:1080", "u:1", "p@ss word", "Work Profile")
        assertEquals("socks5://u%3A1:p%40ss%20word@192.168.1.10:1080#TAILSCALE%20%28Work%20Profile%29", withAuth)
    }

    // --- Mesh pulse widget ---

    @Test
    fun pulseModelRoundTripAndSchemaCheck() {
        val model = PulseWidgetModel(
            on = true,
            status = WidgetStatus.CONNECTED,
            statusText = "Connected",
            title = "Tailnet",
            online = 3,
            total = 5,
            peersText = "3/5 online",
            relay = "fra",
            relayLabel = "DERP fra",
            tailnetIp = "100.64.0.10",
            refreshLabel = "Refresh",
            copyLabel = "Copy",
            locale = "en",
        )
        assertEquals(model, decodePulseModel(encodeModel(model)))
        assertNotEquals(encodeModel(model), encodeModel(model.copy(online = 4, peersText = "4/5 online")))
        assertNull(decodePulseModel(null))
        assertNull(decodePulseModel("bad json"))
        assertNull(decodePulseModel(encodeModel(model.copy(schema = WIDGET_SCHEMA + 1))))
    }

    // --- Account switcher widget ---

    @Test
    fun accountsModelRoundTripAndSchemaCheck() {
        val model = AccountsWidgetModel(
            title = "Accounts",
            running = true,
            statusHint = "Stop tunnel to switch",
            refreshLabel = "Refresh",
            accounts = listOf(
                AccountRow("first", "Default", active = true),
                AccountRow("second", "Work", active = false),
            ),
            locale = "en",
        )
        assertEquals(model, decodeAccountsModel(encodeModel(model)))
        assertNotEquals(encodeModel(model), encodeModel(model.copy(running = false, statusHint = "")))
        assertNull(decodeAccountsModel(null))
        assertNull(decodeAccountsModel("bad json"))
        assertNull(decodeAccountsModel(encodeModel(model.copy(schema = 0))))
    }

    // --- Pinned peers widget ---

    @Test
    fun pinnedPeersConfigRoundTripAndDefaults() {
        assertEquals(PinnedPeersWidgetConfig(), decodePinnedPeersConfig(null))
        assertEquals(PinnedPeersWidgetConfig(), decodePinnedPeersConfig("bad json"))
        val cfg = PinnedPeersWidgetConfig(listOf("p2", "p1"))
        assertEquals(cfg, decodePinnedPeersConfig(encodePinnedPeersConfig(cfg)))
    }

    @Test
    fun pinnedPeerRowsRespectsPinnedOrderOrTopOnline() {
        val p1 = PinnedPeerRow("p1", "alpha", "100.64.0.1", online = false)
        val p2 = PinnedPeerRow("p2", "Bravo", "100.64.0.2", online = true)
        val p3 = PinnedPeerRow("p3", "charlie", "100.64.0.3", online = true)
        val bad = PinnedPeerRow("", "ghost", "100.64.0.9", online = true)

        // Auto mode (no pinnedIds): online first, then case-insensitive name, skipping invalid IDs.
        val auto = pinnedPeerRows(listOf(p1, p3, bad, p2, p2), emptyList())
        assertEquals(listOf("p2", "p3", "p1"), auto.map { it.id })

        // Pinned mode: exact user order, skipping missing IDs.
        val pinned = pinnedPeerRows(listOf(p1, p2, p3), listOf("p1", "missing", "p3", "p1"))
        assertEquals(listOf("p1", "p3"), pinned.map { it.id })
    }

    @Test
    fun peerShortNameFallsBackCleanly() {
        assertEquals("nas", peerShortName("nas", "nas.tailnet.ts.net.", "100.64.0.2"))
        assertEquals("laptop", peerShortName("  ", "laptop.tailnet.ts.net.", "100.64.0.3"))
        assertEquals("100.64.0.4", peerShortName("", "", "100.64.0.4"))
    }

    @Test
    fun pinnedPeersModelRoundTripAndSchemaCheck() {
        val model = PinnedPeersWidgetModel(
            title = "Pinned peers",
            subtitle = "Top online peers",
            emptyText = "No peers available",
            refreshLabel = "Refresh",
            copyLabel = "Copy peer IPv4",
            offlineLabel = "offline",
            rows = listOf(PinnedPeerRow("p1", "home-nas", "100.64.0.2", online = true)),
            pinnedIds = listOf("p1"),
            locale = "en",
        )
        assertEquals(model, decodePinnedPeersModel(encodeModel(model)))
        assertNull(decodePinnedPeersModel(null))
        assertNull(decodePinnedPeersModel("bad json"))
        assertNull(decodePinnedPeersModel(encodeModel(model.copy(schema = WIDGET_SCHEMA + 1))))
    }
}
