package io.github.bropines.tailscaled.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class ProfileSafetyTest {
    @Test fun unsupportedProfileDoesNotBecomeCatchAll() {
        val original = NetworkProfiles(true, entries = listOf(NetworkProfile("a", transport = ProfileTransport.WIFI)))
        val encoded = AppJson.encodeToString(original)
        assertEquals(original, NetworkProfileStore.decode(encoded))
        assertFalse(NetworkProfileStore.decode(encoded.replace("WIFI", "UNKNOWN")).enabled)
        assertFalse(NetworkProfileStore.decode("{").enabled)
        assertFalse(NetworkProfileStore.decode(null).enabled)
    }

    @Test fun journalIsBoundedNewestFirstAndSuppressesRepeatedObservations() {
        var history = emptyList<ProfileEvent>()
        repeat(75) {
            history = NetworkProfileStore.prepend(history, ProfileEvent(it.toLong(), ProfileEventReason.MATCH, it.toString()))
        }
        assertEquals(50, history.size)
        assertEquals("74", history.first().profileId)
        assertEquals("25", history.last().profileId)
        assertSame(history, NetworkProfileStore.prepend(history, history.first().copy(timeMs = 100)))
    }

    @Test fun wifiNamePreservesSpacesAndCase() {
        assertEquals(" My WiFi ", ProfileNetwork.wifiName("\" My WiFi \""))
        assertNull(ProfileNetwork.wifiName("<unknown ssid>"))
        assertNull(ProfileNetwork.wifiName("\"\""))
    }

    @Test fun adoptingAnUnknownRootListenerDiscardsTheOldBinding() {
        ProfileEgress.bind("a", "127.0.0.1:1010", "", "", adoptedRoot = false)
        assertTrue(ProfileEgress.boundFor("a"))
        assertFalse(ProfileEgress.boundFor("b"))
        ProfileEgress.bind("a", "127.0.0.1:2020", "", "", adoptedRoot = true)
        assertFalse(ProfileEgress.boundFor("a"))
    }

    @Test fun proxyEndpointIsAlwaysNumericLoopback() {
        listOf("127.0.0.2:1234", "0.0.0.0:1234", "[::]:1234", "[::1]:1234").forEach {
            assertTrue(ProfileEgress.loopback(it)!!.address.isLoopbackAddress)
        }
        listOf("127.invalid:8080", "127.0.0.256:80", "10.0.0.1:8080", "127.0.0.1:0", "").forEach {
            assertNull(ProfileEgress.loopback(it))
        }
    }

    private fun connect(reply: ByteArray, user: String = "", password: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        ProfileEgress.tunnel(DataInputStream(reply.inputStream()), out, user, password) {}
        return out.toByteArray()
    }

    @Test fun socks5AllowsDaemonDialBudgetOnlyAfterAuth() {
        val out = ByteArrayOutputStream()
        val input = DataInputStream((byteArrayOf(5, 2, 1, 0, 5, 0, 0, 1) + ByteArray(6)).inputStream())
        var timeout = 0
        ProfileEgress.tunnel(input, out, "a", "b") {
            assertEquals(10, input.available())
            assertEquals(8, out.size())
            timeout = it
        }
        assertTrue(timeout > 15_000)
    }

    @Test fun socks5HandlesBoundAddressesAndUsesNoNameResolution() {
        val request = byteArrayOf(5, 1, 0, 1, 1, 1, 1, 1, 1, 0xbb.toByte())
        val ok = byteArrayOf(5, 0, 5, 0, 0, 1) + ByteArray(6)
        assertArrayEquals(byteArrayOf(5, 1, 0) + request, connect(ok))
        val authenticated = byteArrayOf(5, 2, 1, 0, 5, 0, 0, 4) + ByteArray(18)
        assertArrayEquals(byteArrayOf(5, 1, 2, 1, 1, 97, 1, 98) + request, connect(authenticated, "a", "b"))
        assertTrue(runCatching { connect(ok, "a", "b") }.isFailure)
        assertTrue(runCatching { connect(ok.copyOf(8)) }.isFailure)
        assertTrue(runCatching { connect(byteArrayOf(5, 0, 5, 5)) }.isFailure)
        assertTrue(runCatching { connect(byteArrayOf(5, 2, 1, 1), "a", "b") }.isFailure)
    }
}
