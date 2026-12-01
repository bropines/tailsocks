package io.github.bropines.tailscaled.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LogoutResultTest {
    @Test
    fun `only OK is a success`() {
        assertEquals(LogoutResult.Done, LogoutResult.of("OK"))
        assertEquals(LogoutResult.Unconfirmed, LogoutResult.of("Unconfirmed: LogoutDaemon failed: HTTP 500: offline\n"))
        assertEquals(LogoutResult.Failed("tailscaled is not running"), LogoutResult.of("Error: tailscaled is not running\n"))
        assertEquals(LogoutResult.Failed(""), LogoutResult.of(""))
    }
}
