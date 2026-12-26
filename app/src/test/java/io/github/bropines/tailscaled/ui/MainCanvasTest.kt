package io.github.bropines.tailscaled.ui

import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.MainItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainCanvasTest {
    @Test fun consecutiveSpacersHaveIndependentEditTargetsWithoutAddingSpaceInUse() {
        val spacers = MainItem.entries.filter { it.isSpacer }
        for ((a, b) in spacers.zipWithNext()) {
            val gap = mainGap(a, b)
            assertEquals(0.dp, gap)
            assertEquals(0.dp, canvasCellMinHeight(a, editing = false))
            assertEquals(0.dp, canvasCellMinHeight(b, editing = false))
            val first = maxOf(8.dp, canvasCellMinHeight(a, editing = true))
            val second = maxOf(8.dp, canvasCellMinHeight(b, editing = true))
            assertTrue(first / 2f + gap + second / 2f >= 48.dp)
        }
    }

    @Test fun searchDistinguishesUnavailableBlocksFromHiddenAndVisibleOnes() {
        for (item in listOf(MainItem.EXIT_NODE, MainItem.SUMMARY, MainItem.SPEED_GRAPH)) {
            assertEquals(R.string.main_layout_when_connected, mainSearchUnavailable(item, placed = true, visible = false))
            assertNull(mainSearchUnavailable(item, placed = true, visible = true))
            assertNull(mainSearchUnavailable(item, placed = false, visible = false))
        }
        assertEquals(R.string.main_layout_when_managing, mainSearchUnavailable(MainItem.MANAGED, placed = true, visible = false))
        assertNull(mainSearchUnavailable(MainItem.PROXY, placed = true, visible = true))
        assertNull(mainSearchUnavailable(MainItem.SETTINGS, placed = true, visible = false))
    }
}
