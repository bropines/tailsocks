package io.github.bropines.tailscaled.core

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ShareRoutesTest {
    @get:Rule val root = TemporaryFolder()
    private val lan = "lan:192.168.1.3"
    private val ts = "desktop"
    private fun state() = ShareReply(listening = true, self = "phone", dir = root.root.path,
        lanIP = "192.168.1.2", pins = mapOf(ts to "ab".repeat(32), lan to "cd".repeat(32)))

    @Test fun defaultsAndInvalidConfiguration() {
        assertEquals(ShareRoute.AUTO, ShareRoute.read(root.root))
        for (mode in ShareRoute.entries) {
            File(root.root, "route").writeText(mode.key)
            assertEquals(mode, ShareRoute.read(root.root))
        }
        File(root.root, "route").writeText("broken")
        assertEquals(ShareRoute.TAILSCALE, ShareRoute.read(root.root))
    }

    @Test fun noImplicitTrustFromDiscovery() {
        val s = state()
        assertEquals(ts, ShareRoutes.resolve(s, ts) { error("unexpected probe") }?.peer)
        assertEquals(setOf(ts, lan), ShareRoutes.recipients(s))
        assertNull(ShareRoutes.resolve(s, "unknown") { true })
    }

    @Test fun explicitBindingIsScopedToBothPinsAndNode() {
        val s = state()
        root.newFolder("nodes", "phone")
        assertTrue(ShareRoutes.bind(s, ts, lan))
        assertEquals(mapOf(ts to lan), ShareRoutes.read(s))
        assertTrue(ShareRoutes.read(s.copy(self = "other")).isEmpty())
        for (id in s.pins.keys) {
            assertTrue(ShareRoutes.read(s.copy(pins = s.pins + (id to "ef".repeat(32)))).isEmpty())
        }
        assertFalse(ShareRoutes.bind(s, ts, "lan:10.0.0.2"))
        assertTrue(ShareRoutes.bind(s, ts, null))
        assertTrue(ShareRoutes.read(s).isEmpty())
    }

    @Test fun autoUsesAuthenticatedProbeBeforeOffer() {
        val s = state().copy(links = mapOf(ts to lan))
        assertEquals(setOf(ts), ShareRoutes.recipients(s))
        assertEquals(ts, ShareRoutes.canonical(s, lan))
        assertEquals(lan, ShareRoutes.resolve(s, ts) { it == lan }?.peer)
        assertEquals(ts, ShareRoutes.resolve(s, ts) { false }?.peer)
        assertEquals(ts, ShareRoutes.resolve(s.copy(lanIP = ""), ts) { error("no LAN") }?.peer)
    }

    @Test fun strictModesNeverCrossNetworks() {
        val s = state().copy(links = mapOf(ts to lan))
        val local = s.copy(route = "lan")
        val mesh = s.copy(route = "tailscale")
        assertEquals(setOf(lan), ShareRoutes.recipients(local))
        assertEquals(setOf(ts), ShareRoutes.recipients(mesh))
        assertNull(ShareRoutes.resolve(local, ts) { true })
        assertNull(ShareRoutes.resolve(mesh, lan) { true })
        assertEquals(lan, ShareRoutes.resolve(local, lan) { error("probe") }?.peer)
        assertEquals(ts, ShareRoutes.resolve(mesh, ts) { error("probe") }?.peer)
    }
}
