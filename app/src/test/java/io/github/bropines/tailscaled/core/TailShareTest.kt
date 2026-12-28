package io.github.bropines.tailscaled.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TailShareTest {
    @Test
    fun offerAndDeliveryUseOneLocalIdAndOnlyDeliveryContainsContent() {
        val offer = AppJson.decodeFromString<ShareEvent>(
            """{"dir":"p","kind":"offer","id":"run.local","peerId":"nA","size":20}"""
        )
        assertEquals(20L, offer.size)
        assertTrue(offer.url.isEmpty())
        val received = AppJson.decodeFromString<ShareEvent>(
            """{"dir":"p","kind":"received","id":"run.local","peerId":"nA","url":"https://example.org/"}"""
        )
        assertEquals(offer.id, received.id)
        assertEquals(offer.peerId, received.peerId)
        assertEquals(offer.size, received.url.toByteArray().size.toLong())
        assertEquals(0L, received.size)
    }

    @Test
    fun stoppedBridgeNeverReportsAListenerOrTrust() {
        val off = AppJson.decodeFromString<ShareReply>(
            """{"dir":"p","ok":false,"listening":false,"error":"inactive"}"""
        )
        assertFalse(off.ok)
        assertFalse(off.listening)
        assertTrue(off.pins.isEmpty())
        assertTrue(off.fingerprint.isEmpty())
        val closed = AppJson.decodeFromString<ShareEvent>("""{"kind":"closed","dir":"p"}""")
        assertEquals(off.dir, closed.dir)
        assertTrue(closed.url.isEmpty())
    }

    @Test
    fun streamPreferenceAndActiveBudgetAreSeparate() {
        val legacy = AppJson.decodeFromString<ShareReply>("{}")
        assertEquals(4, legacy.streams)
        assertEquals(4, legacy.effectiveStreams)
        val state = AppJson.decodeFromString<ShareReply>("""{"streams":8,"effectiveStreams":2}""")
        assertEquals(8, state.streams)
        assertEquals(2, state.effectiveStreams)
    }

    @Test
    fun stateUsesStableIdsAndFullFingerprints() {
        val pin = "cd".repeat(32)
        val state = AppJson.decodeFromString<ShareReply>(
            """{"ok":true,"dir":"p","listening":true,"fingerprint":"${"ab".repeat(32)}","pins":{"nA":"$pin"}}"""
        )
        assertTrue(state.ok && state.listening)
        assertEquals(pin, state.pins["nA"])
        assertEquals(64, state.fingerprint.length)
        assertFalse(state.pins.containsKey("100.64.0.1"))
    }
}
