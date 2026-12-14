package io.github.bropines.tailscaled.core

import org.junit.Assert.*
import org.junit.Test

class ControlModeTest {
    @Test fun selectionMatchesTheDaemonEvenWhenBothFlagsAreSet() {
        assertEquals(ControlMode.DIRECT, ControlMode.fromFlags(false, false))
        assertEquals(ControlMode.PROXY, ControlMode.fromFlags(false, true))
        assertEquals(ControlMode.BYEDPI, ControlMode.fromFlags(true, false))
        assertEquals(ControlMode.BYEDPI, ControlMode.fromFlags(true, true))
    }

    @Test fun proxyRequiresAnEndpointBeforeItCanBeEnabled() {
        assertTrue(validControlProxy("SOCKS5", "localhost", "1080"))
        assertTrue(validControlProxy("HTTP", "10.0.0.1", "1"))
        assertTrue(validControlProxy("HTTPS", "[::1]", "65535"))
        for (host in listOf("", " ", "https://example.com", "x:8080", "a@b", "host/abc", "a b")) {
            assertFalse(host, validControlProxy("HTTP", host, "8080"))
        }
        for (port in listOf("0", "65536", "abc", "-1")) {
            assertFalse(port, validControlProxy("SOCKS5", "example.com", port))
        }
    }
}
