package io.github.bropines.tailscaled.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The HTTP proxy's password (patch 41): what Basic authentication cannot carry, as the daemon checks it. */
class HttpProxyAuthTest {
    @Test
    fun `the user name and password Basic authentication can carry`() {
        assertNull(GlobalSettings.httpProxyAuthProblem("user", "secret"))
        assertNull(GlobalSettings.httpProxyAuthProblem("имя", "a:b €"))
        assertEquals(GlobalSettings.HttpAuthProblem.COLON, GlobalSettings.httpProxyAuthProblem("us:er", "secret"))
        assertEquals(GlobalSettings.HttpAuthProblem.COLON, GlobalSettings.httpProxyAuthProblem(":", "x"))
        assertEquals(GlobalSettings.HttpAuthProblem.CONTROL, GlobalSettings.httpProxyAuthProblem("user\n", "secret"))
        assertEquals(GlobalSettings.HttpAuthProblem.CONTROL, GlobalSettings.httpProxyAuthProblem("user", "sec\u007fret"))
        assertEquals(GlobalSettings.HttpAuthProblem.CONTROL, GlobalSettings.httpProxyAuthProblem("user", "sec\u0085ret"))
    }

    @Test
    fun `a root daemon's HTTP proxy asks for no password unless asked`() {
        val spec = RootUtils.RootDaemonSpec(stateDir = "/s", socketPath = "/s/t.sock", logFilePath = "/l", socksAddr = "127.0.0.1:1080", httpAddr = "127.0.0.1:8080")
        assertEquals(false, spec.httpAuth)
    }
}
