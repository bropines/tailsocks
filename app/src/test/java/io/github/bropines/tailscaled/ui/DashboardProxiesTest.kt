package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.core.ExposureFacts
import io.github.bropines.tailscaled.core.ExposureItem
import io.github.bropines.tailscaled.core.ExposureNet
import org.junit.Assert.*
import org.junit.Test

class DashboardProxiesTest {
    @Test fun dnsEndpointIsForClients() {
        assertNull(localEndpoint(""))
        assertEquals("127.0.0.1:1053", localEndpoint("0.0.0.0:1053"))
        assertEquals("[::1]:1053", localEndpoint("[::]:1053"))
    }

    @Test fun openingSocksDoesNotOpenHttpOrDns() {
        val facts = ExposureFacts(socks5 = "127.0.0.1:48115", http = "127.0.0.1:8888",
            dns = "127.0.0.1:1053", tailnetOpen = setOf(ExposureItem.SOCKS5))
        assertEquals(ProxyExposure(false, true, false, false, false), proxyExposure(facts))
        assertFalse(proxyExposure(facts.copy(net = ExposureNet.VPN)).tailnet)
        assertFalse(proxyExposure(facts.copy(shieldsUp = true)).tailnet)
        assertTrue(proxyExposure(facts.copy(tailnetOpen = setOf(ExposureItem.DNS_PROXY))).dns)
    }

    @Test fun httpWithoutLoginIsNotProtectedBySocksPassword() {
        val facts = ExposureFacts(socks5 = "0.0.0.0:48115", socks5Login = true, http = "0.0.0.0:8080", lanAccess = true)
        assertEquals(ProxyExposure(true, false, true, false, true), proxyExposure(facts))
        assertFalse(proxyExposure(facts.copy(httpLogin = true)).unguardedLan)
        assertFalse(proxyExposure(facts.copy(http = "", socks5 = "")).lan)
    }
}
