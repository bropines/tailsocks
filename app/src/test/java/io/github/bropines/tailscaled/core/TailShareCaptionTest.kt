package io.github.bropines.tailscaled.core

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.encodeToString

class TailShareCaptionTest {
    @Test fun explicitChoiceAndByteLimits() {
        assertNull(ShareCaption.selected(false, "note", false))
        assertNull(ShareCaption.selected(true, " ", false))
        assertNull(ShareCaption.selected(true, "bad\u0000text", false))
        assertNull(ShareCaption.selected(true, "intent://example.org", true))
        assertNull(ShareCaption.selected(true, "я".repeat(32769), false))
        val caption = requireNotNull(ShareCaption.selected(true, "я".repeat(32768), false))
        assertEquals(65536L, caption.bytes)
        assertEquals("text", caption.kind)
        val link = requireNotNull(ShareCaption.selected(true, " https://example.org ", true))
        assertEquals("link", link.kind)
        assertEquals("https://example.org", link.value)
    }

    @Test fun retryKeepsOnlyFileManifest() {
        val note = requireNotNull(ShareCaption.selected(true, "Пример подписи", false))
        val job = ShareJob("/node", "n1", "peer", "pin", "id", "pic.png", "image/png", 12L,
            listOf(ShareEntry("pic.png", "image/png", size = 12L)), hadCaption = true)
        val send = ShareWork(job, "sending", total = job.size + note.bytes)
        val last = ShareEvent("progress", job.dir, peerId = job.peer, self = job.self, uuid = job.uuid,
            outbound = true, size = send.total, done = send.total)
        assertEquals(SharePhase.VERIFYING, send.advance(last).phase)
        val json = AppJson.encodeToString(job)
        assertFalse(json.contains(note.value))
        assertFalse(note.toString().contains(note.value))
        val retry = ShareWork(AppJson.decodeFromString<ShareJob>(json), "sending")
        assertTrue(retry.job.hadCaption)
        assertEquals(12L, retry.total)
        assertSame(retry, retry.advance(last))
    }
}
