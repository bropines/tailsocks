package io.github.bropines.tailscaled.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TunDeviceTest {
    @Test
    fun delayedDestroyCannotStopTheSuccessor() {
        val owner = TunOwner<Any>()
        val a = Any()
        val b = Any()
        val stopped = mutableListOf<Any>()
        owner.claim(a) { stopped.add(it) }
        owner.claim(a) { stopped.add(it) }
        owner.claim(b) { stopped.add(it) }
        owner.release(a) { stopped.add(a) }
        assertEquals(listOf(a), stopped)
        owner.release(b) { stopped.add(b) }
        owner.release(b) { stopped.add(b) }
        assertEquals(listOf(a, b), stopped)
    }

    @Test
    fun searchDomainsFollowTheProfileAcrossRestarts() {
        val cache = TunSearchDomains()
        val a = listOf("a.example", "a.internal")
        val b = listOf("b.example")
        assertEquals(a, cache.read("a", true, true) { "a.example,a.internal" })
        assertEquals(emptyList<String>(), cache.read("b", true, true) { null })
        assertEquals(b, cache.read("b", true, true) { "b.example" })
        assertEquals(a, cache.read("a", true, true) { null })
        assertEquals(emptyList<String>(), cache.read("b", false, true) { error("DNS disabled") })
        assertNull(cache.read("b", true, false) { null })
        assertEquals(b, cache.read("b", true, true) { null })
        assertEquals(emptyList<String>(), cache.read("b", true, false) { "" })
        assertEquals(emptyList<String>(), cache.read("b", true, true) { null })
        assertEquals(a, cache.read("a", true, true) { null })
    }

    @Test
    fun hevAddressesPreserveHostBitsAndRejectInvalidInput() {
        assertEquals("10.0.0.1" to 8, hevAddress(""))
        assertEquals("10.1.2.3" to 8, hevAddress("10.1.2.3"))
        assertEquals("10.1.2.3" to 24, hevAddress(" 10.1.2.3/24 "))
        for (invalid in listOf(
            "garbage", "host/24", "10.1.2.3/-1", "10.1.2.3/33", "10.1.2.3/not-a-number",
            "10.1.2.3/24/16", "10.1.2.300/24", "127.0.0.1/8", "0.0.0.0/0", "fd00::1/64"
        )) assertNull(invalid, hevAddress(invalid))
    }
}
