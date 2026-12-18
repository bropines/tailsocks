package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetcheckPortMappingTest {
    @Test fun onlyKnownSkipReasonsGetHints() {
        assertNull(portMappingHint(null))
        assertNull(portMappingHint("future"))
        assertEquals(R.string.netcheck_no_gateway, portMappingHint("no_gateway"))
        assertEquals(R.string.netcheck_public_gateway, portMappingHint("non_private_gateway"))
        assertEquals(R.string.netcheck_no_subnet, portMappingHint("no_matching_interface"))
    }

    @Test fun skippedAndNoResponseAreDifferent() {
        assertNull(portMappingProtocols(null, null, null))
        assertEquals(emptyList<String>(), portMappingProtocols(false, false, false))
    }

    @Test fun reportsOnlyProtocolsThatAnswered() {
        assertEquals(listOf("UPnP", "NAT-PMP", "PCP"), portMappingProtocols(true, true, true))
        assertEquals(listOf("NAT-PMP"), portMappingProtocols(false, true, null))
    }
}
