package io.github.bropines.tailscaled.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetcheckPortMappingTest {
    @Test fun skippedAndNoResponseAreDifferent() {
        assertNull(portMappingProtocols(null, null, null))
        assertEquals(emptyList<String>(), portMappingProtocols(false, false, false))
    }

    @Test fun reportsOnlyProtocolsThatAnswered() {
        assertEquals(listOf("UPnP", "NAT-PMP", "PCP"), portMappingProtocols(true, true, true))
        assertEquals(listOf("NAT-PMP"), portMappingProtocols(false, true, null))
    }
}
