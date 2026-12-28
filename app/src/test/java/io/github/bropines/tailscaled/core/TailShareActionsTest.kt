package io.github.bropines.tailscaled.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TailShareActionsTest {
    private val request = ShareEvent("offer", "/profile", id = "session.123", self = "phone", peerId = "laptop")
    private val link = request.copy(kind = "received", url = "https://example.org")
    private val actions = ShareActions()

    @Test fun defaultsAndOptOutAreIndependent() {
        val text = request.copy(type = "text")
        val message = text.copy(kind = "received", text = link.url)
        assertEquals(ShareActions.Action.BROWSER, actions.action(request, link))
        assertEquals(ShareActions.Action.COPY, actions.action(text, message))
        assertNull(actions.copy(web = false).action(request, link))
        assertNull(actions.copy(copy = false).action(text, message))
        assertEquals(ShareActions.Action.COPY, actions.copy(web = false).action(text, message))
    }

    @Test fun customSchemesAndImagesNeedTheirOwnOptIn() {
        val app = link.copy(url = "tg://resolve?domain=example")
        assertNull(actions.action(request, app))
        assertEquals(ShareActions.Action.APP, actions.copy(apps = true).action(request, app))
        assertNull(actions.copy(apps = true).action(request, app.copy(url = "intent://example")))
        val photo = request.copy(type = "image")
        val received = photo.copy(kind = "received", path = "photo.bin")
        assertNull(actions.action(photo, received))
        assertEquals(ShareActions.Action.PREVIEW, actions.copy(preview = true).action(photo, received))
    }

    @Test fun savePickerOnlyForAcceptedFilesWhenOptedIn() {
        for (type in listOf("file", "batch")) {
            val offer = request.copy(type = type)
            val item = offer.copy(kind = "received", path = "inbox")
            assertNull(actions.action(offer, item))
            val optedIn = actions.copy(save = true)
            assertEquals(ShareActions.Action.SAVE, optedIn.action(offer, item))
            assertNull(optedIn.action(offer, item.copy(path = "")))
            assertNull(optedIn.action(offer, item.copy(peerId = "other")))
            assertNull(optedIn.action(offer, item.copy(kind = "progress")))
        }
    }

    @Test fun noActionOnStaleOrUnrelatedEvents() {
        for (invalid in listOf(link.copy(dir = "other"), link.copy(self = "other"), link.copy(peerId = "other"),
            link.copy(id = "new.123"), link.copy(outbound = true), link.copy(type = "text"),
            link.copy(kind = "progress"), link.copy(kind = "failed"))) assertNull(actions.action(request, invalid))
        assertNull(actions.action(link, link))
    }
}
