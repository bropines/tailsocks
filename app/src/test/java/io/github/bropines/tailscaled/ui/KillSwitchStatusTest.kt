package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.core.CardState
import io.github.bropines.tailscaled.core.liveStatusOf
import io.github.bropines.tailscaled.models.HealthWarning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the app says while the exit node kill switch blocks, as the daemon reports it (patch 31). */
class KillSwitchStatusTest {
    private val blocking = HealthWarning(code = EXIT_GUARD_CODE, severity = "high")
    private val directDns = HealthWarning(code = EXIT_GUARD_DNS_CODE, severity = "medium")

    @Test
    fun `blocking is a connection problem on the card and in the notification`() {
        for (fallback in listOf(false, true)) {
            val shown = visibleWarnings(listOf(directDns, blocking), nowMs = 0)
            assertTrue(warningsDegradeConnection(shown, fallback))
            assertTrue(killSwitchBlocks(shown))
            val live = liveStatusOf("Running", listOf(directDns, blocking), 0, fallback)
            assertEquals(CardState.DEGRADED, live.state)
            // The notification names the block, not the DNS beside it.
            assertEquals(EXIT_GUARD_CODE, live.issue?.code)
        }
    }

    @Test
    fun `direct DNS alone is shown and changes no state`() {
        val shown = visibleWarnings(listOf(directDns), nowMs = 0)
        assertEquals(listOf(directDns), shown)
        assertFalse(warningsDegradeConnection(shown, dnsHasFallback = false))
        assertFalse(killSwitchBlocks(shown))
        assertEquals(CardState.CONNECTED, liveStatusOf("Running", listOf(directDns), 0, false).state)
    }

    @Test
    fun `no warning leaves everything as it was`() {
        assertFalse(warningsDegradeConnection(emptyList(), dnsHasFallback = false))
        assertFalse(killSwitchBlocks(emptyList()))
        assertEquals(CardState.CONNECTED, liveStatusOf("Running", emptyList(), 0, false).state)
    }

    @Test
    fun `a block is shown only once it has settled`() {
        val young = blocking.copy(brokenSinceMs = 1_000)
        assertFalse(killSwitchBlocks(visibleWarnings(listOf(young), nowMs = 1_000 + HEALTH_SETTLE_MS - 1)))
        assertTrue(killSwitchBlocks(visibleWarnings(listOf(young), nowMs = 1_000 + HEALTH_SETTLE_MS)))
    }
}
