package io.github.bropines.tailscaled.core

import org.junit.Assert.assertEquals
import org.junit.Test

class BatteryNoticeTest {
    @Test
    fun `returning from VPN consent without a Doze exemption is not a background restriction`() {
        repeat(3) {
            assertEquals(BatteryBanner(null), batteryBanner(true, false, false, null))
        }
    }

    @Test
    fun `real restriction wins over a Doze exemption or an old Doze dismissal`() {
        assertEquals(
            BatteryBanner(BatteryNotice.RESTRICTED),
            batteryBanner(true, true, true, BatteryNotice.DOZE.name)
        )
    }

    @Test
    fun `dismissal lasts until Android confirms that the restriction was removed`() {
        val dismissed = BatteryNotice.RESTRICTED.name
        assertEquals(BatteryBanner(null), batteryBanner(true, true, null, dismissed))
        assertEquals(BatteryBanner(null), batteryBanner(true, null, false, dismissed))
        assertEquals(BatteryBanner(null, clearDismissal = true), batteryBanner(true, false, null, dismissed))
        assertEquals(BatteryBanner(BatteryNotice.RESTRICTED), batteryBanner(true, true, null, null))
    }

    @Test
    fun `older Android offers Doze advice only for a known missing exemption`() {
        assertEquals(BatteryBanner(BatteryNotice.DOZE), batteryBanner(false, null, false, null))
        assertEquals(BatteryBanner(null), batteryBanner(false, null, false, BatteryNotice.DOZE.name))
        assertEquals(BatteryBanner(null), batteryBanner(false, null, null, null))
        assertEquals(BatteryBanner(null), batteryBanner(false, null, true, null))
    }
}
