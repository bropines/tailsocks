package io.github.bropines.tailscaled.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaildropPathsTest {
    /** Two dots inside a name are a file name, not a way up (`notes..txt` was refused before 6.5.4). */
    @Test fun namesWithDoubleDotsAreFiles() {
        for (name in listOf("notes..txt", "archive..tar.gz", "..hidden", "end..", "a.b", ".profile")) {
            assertTrue(name, TaildropPaths.isSafeComponent(name))
        }
    }

    @Test fun refusesWhatLeavesTheDirectory() {
        for (name in listOf("", ".", "..", "../keys", "a/b", "/abs", "x\u0000y")) {
            assertFalse(name, TaildropPaths.isSafeComponent(name))
        }
    }

    @Test fun accountIdsFollowTheSameRule() {
        assertTrue(TaildropPaths.isSafeAccountId("acc..1"))
        assertFalse(TaildropPaths.isSafeAccountId(".."))
        assertFalse(TaildropPaths.isSafeAccountId("a/b"))
    }
}
