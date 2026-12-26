package io.github.bropines.tailscaled.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CompactWidgetLayoutTest {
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
