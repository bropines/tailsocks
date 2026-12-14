package io.github.bropines.tailscaled.core

import io.github.bropines.tailscaled.appfunctions.connectInputProblem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationRequestsTest {
    @Test
    fun enablingTunRequiresConsentAndUserspace() {
        for (consent in listOf(true, false, null)) {
            assertNotNull(tunAutomationRefusal(enabled = true, root = true, consent = consent))
            assertNull(tunAutomationRefusal(enabled = false, root = true, consent = consent))
            assertNull(tunAutomationRefusal(enabled = false, root = false, consent = consent))
        }
        assertNotNull(tunAutomationRefusal(true, false, null))
        assertNotNull(tunAutomationRefusal(true, false, false))
        assertNull(tunAutomationRefusal(true, false, true))
    }

    @Test
    fun serviceRefusalIsReportedToAutomation() {
        assertTrue(serviceCommandAccepted { true })
        assertFalse(serviceCommandAccepted { false })
        assertFalse(serviceCommandAccepted { throw IllegalStateException() })
        assertFalse(serviceCommandAccepted { throw SecurityException() })
    }

    @Test
    fun connectNeverClearsAChoiceByTrimmingAndDoesNotInterpretBest() {
        assertNull(connectInputProblem(""))
        assertNull(connectInputProblem(" 100.64.1.2 "))
        assertNotNull(connectInputProblem(" \t "))
        assertNotNull(connectInputProblem(" Best "))
    }
}
