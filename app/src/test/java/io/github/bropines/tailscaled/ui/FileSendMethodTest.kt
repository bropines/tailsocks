package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.ui.FileSendMethod.*
import org.junit.Assert.assertEquals
import org.junit.Test

class FileSendMethodTest {
    @Test fun textAndLinksAlwaysUseTailShare() {
        FileSendMethod.entries.forEach {
            assertEquals(SHARE, it.resolve(hasFiles = false, hasText = true))
        }
    }

    @Test fun ordinaryFilesRespectChoice() {
        FileSendMethod.entries.forEach { assertEquals(it, it.resolve(hasFiles = true)) }
    }

    @Test fun neverSilentlyLoseCaptions() {
        assertEquals(ASK, DROP.resolve(hasFiles = true, hasText = true))
        assertEquals(SHARE, SHARE.resolve(hasFiles = true, hasText = true))
    }

    @Test fun blockedTaildropRequiresExplicitAlternative() {
        assertEquals(ASK, DROP.resolve(hasFiles = true, dropBlocked = true))
        assertEquals(ASK, ASK.resolve(hasFiles = true, dropBlocked = true))
        assertEquals(SHARE, SHARE.resolve(hasFiles = true, dropBlocked = true))
    }
}
