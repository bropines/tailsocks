package io.github.bropines.tailscaled.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebUiBrowserUrlTest {
    @Test fun opensBoundAddressOrLoopbackForWildcards() {
        for (addr in listOf("127.0.0.1:8080", "0.0.0.0:8080", ":8080")) {
            assertEquals("http://127.0.0.1:8080/", webUiBrowserUrl(addr))
        }
        assertEquals("http://[::1]:9090/", webUiBrowserUrl("[::]:9090"))
        assertEquals("http://[fd7a::1]:8080/", webUiBrowserUrl("[fd7a::1]:8080"))
        assertEquals("http://localhost:9000/", webUiBrowserUrl("localhost:9000"))
    }

    @Test fun ignoresInvalidOrNonListenerAddresses() {
        for (addr in listOf("", "host", ":0", "localhost:65536", "http://host:80", "a@b:80", "host:80/path", "host:80?q", "host:80#x")) {
            assertNull(addr, webUiBrowserUrl(addr))
        }
    }
}
