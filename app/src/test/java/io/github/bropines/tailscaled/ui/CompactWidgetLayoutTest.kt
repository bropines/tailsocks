package io.github.bropines.tailscaled.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CompactWidgetLayoutTest {
    @Test fun smallHistoryReservesARowBeforeItsHeading() {
        assertEquals(1, transferWidgetLayout(104f, 1f, false).rows)
        val scaled = transferWidgetLayout(104f, 1.25f, false)
        assertEquals(false, scaled.heading)
        assertEquals(1, scaled.rows)
        assertEquals(0, transferWidgetLayout(56f, 1f, true).rows)
        assertEquals(5, transferWidgetLayout(230f, 1f, false).rows)
    }

    private val profiles = listOf("abcdefghij", "test", "another")

    @Test fun narrowBarDoesNotStartASecondChip() {
        assertEquals(1, accountChipsThatFit(180f, 1f, 1f, profiles))
        assertEquals(2, accountChipsThatFit(336f, 1f, 1f, profiles))
    }

    @Test fun scalingAndWideGlyphsReduceCapacity() {
        assertEquals(1, accountChipsThatFit(336f, 1.25f, 1.3f, profiles))
        assertEquals(0, accountChipsThatFit(180f, 1f, 1f, listOf("アカウントテスト")))
        assertEquals(0, accountChipsThatFit(180f, 1f, 1f, emptyList()))
    }

    @Test fun largeWidgetsStillStopAtThree() {
        assertEquals(3, accountChipsThatFit(800f, 1f, 1f, profiles + "extra"))
    }
}
