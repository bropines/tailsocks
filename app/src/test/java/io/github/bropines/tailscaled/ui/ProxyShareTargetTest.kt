package io.github.bropines.tailscaled.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyShareTargetTest {
    private fun endpoint(
        mode: ProxyWidgetMode,
        socks: String = "127.0.0.1:48115",
        lan: Boolean = true,
        lanIp: String? = "192.168.10.2",
        tailnet: Boolean = true,
        tailnetIp: String = "100.64.1.1",
    ) = resolveProxyEndpoint(mode, socks, lan, lanIp, tailnetIp, tailnet)

    @Test
    fun rejectsDisabledOrChangedListenerAndProfileEvenWhenHostMatches() {
        for (mode in ProxyWidgetMode.entries) {
            val current = endpoint(mode)
            val target = ProxyShareTarget(mode, current.hostPort, "first")
            assertTrue(target.matches(current, "first"))
            assertFalse(target.matches(endpoint(mode, socks = ""), "first"))
            assertFalse(target.matches(endpoint(mode, socks = "127.0.0.1:1080"), "first"))
            assertFalse(target.matches(current, "second"))
            assertFalse(target.copy(accountId = "").matches(current, ""))
        }
    }

    @Test
    fun localUsesTheCompleteBracketedIpv6Address() {
        val mode = ProxyWidgetMode.LOCAL
        val target = ProxyShareTarget(mode, "[::1]:48115", "first")
        assertTrue(target.matches(endpoint(mode, socks = "[::1]:48115"), "first"))
        assertFalse(target.matches(endpoint(mode, socks = "[::2]:48115"), "first"))
    }

    @Test
    fun lanRequiresSameIpAndPermissionForEveryAction() {
        val mode = ProxyWidgetMode.LAN
        val target = ProxyShareTarget(mode, "192.168.10.2:48115", "first")
        assertFalse(target.matches(endpoint(mode, lan = false), "first"))
        assertFalse(target.matches(endpoint(mode, lanIp = null), "first"))
        assertFalse(target.matches(endpoint(mode, lanIp = "192.168.10.3"), "first"))
    }

    @Test
    fun tailnetRequiresCurrentIpAndListenerAccess() {
        val mode = ProxyWidgetMode.TAILNET
        val target = ProxyShareTarget(mode, "100.64.1.1:48115", "first")
        assertFalse(target.matches(endpoint(mode, tailnet = false), "first"))
        assertFalse(target.matches(endpoint(mode, tailnetIp = ""), "first"))
        assertFalse(target.matches(endpoint(mode, tailnetIp = "100.64.1.2"), "first"))
    }

    @Test
    fun profileSwitchChangesTheModelEvenWhenTheAddressIsUnchanged() {
        val model = ProxyWidgetModel(accountId = "first", hostPort = "127.0.0.1:48115")
        assertEquals(model, decodeProxyModel(encodeModel(model)))
        assertFalse(encodeModel(model) == encodeModel(model.copy(accountId = "second")))
    }
}
