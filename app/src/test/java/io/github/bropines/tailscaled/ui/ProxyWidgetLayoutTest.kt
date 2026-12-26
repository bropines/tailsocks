package io.github.bropines.tailscaled.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyWidgetLayoutTest {
    private val proxy = ProxyWidgetModel(
        available = true,
        hostPort = "127.0.0.1:48115",
        copyIpLabel = "IP",
        copyPortLabel = "Порт",
        copyAllLabel = "IP:Порт",
    )

    @Test
    fun pocoFourCellBarKeepsTheOriginalCopyAndShareActions() {
        val model = proxy.copy(hostPort = "127.199.44.19:48115")
        for (scale in listOf(.8f, 1f, 1.25f)) {
            val bar = proxyWidgetLayout(267f, 58f, scale, 1f, model)
            assertTrue(bar.chips && bar.share && bar.caption)
            assertFalse(bar.shortAddress || bar.refresh || bar.copyIcon)
        }
    }

    @Test
    fun minimumBarKeepsTheAddressAndOneCopyButton() {
        val bar = proxyWidgetLayout(180f, 40f, 1f, 1f, proxy)
        assertEquals(1, bar.rows)
        assertFalse(bar.shortAddress)
        assertTrue(bar.copyIcon)
        assertFalse(bar.chips || bar.refresh || bar.share)
    }

    @Test
    fun tinyWidgetWithToggleLeavesTheAddressItselfTappable() {
        val tiny = proxyWidgetLayout(110f, 40f, 1.25f, 1f, proxy.copy(showToggle = true))
        assertTrue(tiny.shortAddress)
        assertFalse(tiny.copyIcon || tiny.chips || tiny.share || tiny.refresh)
        assertTrue(tiny.buttonScale * 32f + 4f <= 40f)
    }

    @Test
    fun tallWidgetFitsCopyOnItsOwnLine() {
        val tall = proxyWidgetLayout(180f, 100f, 1f, 1f, proxy.copy(showToggle = true))
        assertEquals(3, tall.rows)
        assertTrue(tall.chips)
        assertFalse(tall.share)
        val large = proxyWidgetLayout(180f, 100f, 1.25f, 1f, proxy.copy(showToggle = true))
        assertEquals(2, large.rows)
        assertTrue(large.copyIcon && large.share)
        assertFalse(large.chips)
    }

    @Test
    fun wideWidgetsShowSharingAndSplitCopyAtAllWidgetScales() {
        for (scale in listOf(.8f, 1f, 1.25f)) {
            val wide = proxyWidgetLayout(480f, 40f, scale, 1f, proxy.copy(showToggle = true))
            assertTrue(wide.chips && wide.share)
            assertFalse(wide.shortAddress || wide.copyIcon)
        }
    }

    @Test
    fun longTranslationsAndLargeFontsFallBackToIcons() {
        val model = proxy.copy(copyAllLabel = "Скопировать адрес и порт")
        val layout = proxyWidgetLayout(260f, 100f, 1f, 1.5f, model)
        assertFalse(layout.chips)
        assertTrue(layout.copyIcon && layout.share)
    }

    @Test
    fun unavailableProxiesCanRefreshButCannotShare() {
        val layout = proxyWidgetLayout(180f, 40f, 1f, 1f, proxy.copy(available = false))
        assertTrue(layout.refresh)
        assertFalse(layout.copyIcon || layout.chips || layout.share)
    }
}
