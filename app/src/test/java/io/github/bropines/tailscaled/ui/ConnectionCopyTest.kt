package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.core.ExposureNet
import io.github.bropines.tailscaled.core.TailnetListener
import org.junit.Assert.*
import org.junit.Test

class ConnectionCopyTest {
    @Test fun keepsAliasAndFormatsDialableAddresses() {
        assertEquals("127.20.30.40:48115", localEndpoint("127.20.30.40:48115"))
        assertEquals("127.0.0.1:8080", localEndpoint("0.0.0.0:8080"))
        assertEquals("[::1]:53", localEndpoint("[::]:53"))
        assertEquals("[fd00::7]:1053", localEndpoint("[fd00::7]:1053"))
        for (invalid in listOf("localhost:0", "127.0.0.1:65536", "123", "x:y", "user@x:80")) {
            assertNull(localEndpoint(invalid))
        }
    }

    @Test fun editsKeepTheOtherPartAndAcceptIpv6WithOrWithoutBrackets() {
        assertEquals("127.40.50.60:48115", editedEndpoint("127.40.50.60", "48115"))
        assertEquals("[::1]:8080", editedEndpoint("::1", "8080"))
        assertEquals("[::1]:8080", editedEndpoint("[::1]", "8080"))
        assertEquals("0.0.0.0:53", editedEndpoint("0.0.0.0", "53"))
        for (invalid in listOf("", "127.0.0.1:42", "user@localhost", "http://host", "host/")) {
            assertNull(editedEndpoint(invalid, "1234"))
        }
        assertNull(editedEndpoint("localhost", "65536"))
    }

    @Test fun encodesCredentialsExactlyOnceAndRequiresBothFields() {
        val endpoint = "[::1]:1080"
        assertEquals("socks5://a%20b%40:%23%25%3A%D0%AF@[::1]:1080#TAILSCALE%20%28A%29",
            sagerLink(endpoint, "a b@", "#%:Я", "A"))
        assertFalse(sagerLink(endpoint, "user", "", "A").contains('@'))
        assertFalse(sagerLink(endpoint, "", "pass", "A").contains('@'))
    }

    @Test fun visibilityDependsOnListenerAndEngine() {
        val socks = TailnetListener.SOCKS5
        val open = setOf(socks)
        assertTrue(proxyReachable(ExposureNet.NETSTACK, socks, open, false))
        assertFalse(proxyReachable(ExposureNet.NETSTACK, TailnetListener.HTTP_PROXY, open, true))
        assertFalse(proxyReachable(ExposureNet.VPN, socks, open, true))
        assertTrue(proxyReachable(ExposureNet.INTERFACE, socks, emptySet(), true))
        assertFalse(proxyReachable(ExposureNet.INTERFACE, socks, open, false))
    }

    @Test fun backendPortIsIndependentOfThePublicPort() {
        assertEquals(9090, serveTargetPort("localhost:9090/web", false))
        assertEquals(443, serveTargetPort("https+insecure://localhost", false))
        assertEquals(22, serveTargetPort("[::1]:22", true))
        assertNull(serveTargetPort("localhost", true))
        assertNull(serveTargetPort("localhost:65536", false))
    }
}
