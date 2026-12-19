package io.github.bropines.tailscaled.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NetworkSnapshotTest {
    @Test fun gatewayAndNetworkIdentityCountEvenWithIdenticalAddresses() {
        val route = NetworkSnapshot.Route(1L, "wlan0", "192.168.1.1")
        val report = NetworkSnapshot.Report(route, "[]")
        assertEquals(report, report.copy(route = route.copy()))
        assertNotEquals(report, report.copy(route = route.copy(gateway = "192.168.1.254")))
        assertNotEquals(report, report.copy(route = route.copy(gateway = "")))
        assertNotEquals(report, report.copy(route = route.copy(network = 2L)))
        assertNotEquals(report, report.copy(route = route.copy(name = "eth0")))
    }
}
