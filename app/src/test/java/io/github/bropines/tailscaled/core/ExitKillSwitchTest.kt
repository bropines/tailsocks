package io.github.bropines.tailscaled.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExitKillSwitchTest {

    @Test
    fun `each mode has its own switch`() {
        for (other in listOf(false, true)) {
            assertFalse(ExitKillSwitch.effective(rootMode = false, switch = false, rootSwitch = other))
            assertTrue(ExitKillSwitch.effective(rootMode = false, switch = true, rootSwitch = other))
            assertFalse(ExitKillSwitch.effective(rootMode = true, switch = other, rootSwitch = false))
            assertTrue(ExitKillSwitch.effective(rootMode = true, switch = other, rootSwitch = true))
        }
    }

    @Test
    fun `an offline exit node is not taken off by itself under the kill switch`() {
        assertTrue(ExitKillSwitch.autoDirect(setting = true, killSwitch = false))
        assertFalse(ExitKillSwitch.autoDirect(setting = true, killSwitch = true))
        assertFalse(ExitKillSwitch.autoDirect(setting = false, killSwitch = false))
    }

    @Test
    fun `direct DNS does not go around a filtering resolver`() {
        assertTrue(ExitKillSwitch.directDns(setting = true, dnsRescue = true))
        assertFalse(ExitKillSwitch.directDns(setting = true, dnsRescue = false))
        assertFalse(ExitKillSwitch.directDns(setting = false, dnsRescue = true))
    }

    @Test
    fun `the root rules stay only for a selected exit node on a device that is ours`() {
        assertTrue(ExitKillSwitch.holdsRootRules(on = true, exitNodeId = "n1", yielded = false))
        assertFalse(ExitKillSwitch.holdsRootRules(on = false, exitNodeId = "n1", yielded = false))
        assertFalse(ExitKillSwitch.holdsRootRules(on = true, exitNodeId = "", yielded = false))
        assertFalse(ExitKillSwitch.holdsRootRules(on = true, exitNodeId = "n1", yielded = true))
    }

    @Test
    fun `a root daemon has no kill switch unless asked`() {
        val spec = RootUtils.RootDaemonSpec(stateDir = "/s", socketPath = "/s/sock")
        assertFalse(spec.exitGuard)
        assertFalse(spec.exitGuardCgnat)
        assertFalse(spec.exitGuardDns)
        assertEquals("", spec.exitGuardAllow)
    }

    /** The routes the daemon writes (the core's net/exitblock) are the ones the cleanup removes. */
    @Test
    fun `the cleanup and the daemon agree on the unreachable routes`() {
        assertEquals("2000000000", RootRouting.KILL_SWITCH_METRIC)
        val core = listOf(
            File("../appctr/tailscale_src/net/exitblock/exitblock.go"),
            File("appctr/tailscale_src/net/exitblock/exitblock.go"),
        ).first { it.isFile }.readText()
        assertTrue(core.contains("\n\tTable = ${RootRouting.DAEMON_TABLE}\n"))
        assertTrue(core.contains("\n\tMetric = ${RootRouting.KILL_SWITCH_METRIC}\n"))
        val cleanup = RootUtils.routingCleanupScript()
        for (ip in listOf("ip", "ip -6")) {
            assertTrue(cleanup.contains("\n$ip route del unreachable default table 52 metric 2000000000 2>/dev/null || true\n"))
        }
    }
}
