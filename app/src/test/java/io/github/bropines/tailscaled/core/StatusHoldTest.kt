package io.github.bropines.tailscaled.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusHoldTest {
    @Test
    fun firstUseAndUnknownPreferencesOpenTheModePicker() {
        for (id in listOf(null, "", "unknown")) {
            assertEquals(StatusHold.TUNNEL_MODE, StatusHold.resolve(id, touch = true))
        }
    }

    @Test
    fun allChoicesSurviveReadingThePreferenceAndAreIncludedInBackups() {
        assertTrue(Gestures.KEY_STATUS_HOLD in Gestures.KEYS)
        for (action in StatusHold.entries) {
            assertEquals(action, StatusHold.resolve(action.id, touch = true))
        }
        assertEquals(StatusHold.NONE, StatusHold.resolve("none", touch = true))
        assertEquals(StatusHold.ASIDE, StatusHold.resolve("aside", touch = true))
    }

    @Test
    fun remoteKeepsItsOriginalActionEvenWithPreferencesRestoredFromAPhone() {
        for (id in StatusHold.entries.map { it.id } + listOf(null, "")) {
            assertEquals(StatusHold.ASIDE, StatusHold.resolve(id, touch = false))
        }
    }
}
