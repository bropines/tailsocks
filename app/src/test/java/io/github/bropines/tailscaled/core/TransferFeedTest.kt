package io.github.bropines.tailscaled.core

import org.junit.Assert.*
import org.junit.Test

class TransferFeedTest {
    @Test fun historyIsBoundedButUnreadCountsAreIndependent() {
        var feed = Receipts()
        repeat(30) { feed = feed.add(Arrival(it % 2 == 0, it.toLong(), "file", 100, 1)) }
        assertEquals((29L downTo 18L).toList(), feed.rows.map { it.at })
        assertEquals(15, feed.share)
        assertEquals(15, feed.drop)
        val seen = feed.seen(true)
        assertEquals(0, seen.share)
        assertEquals(15, seen.drop)
        assertEquals(seen, seen.seen(true))
        assertEquals(feed.rows, seen.seen(false).rows)
        assertEquals(0, seen.seen(false).drop)
        assertEquals(seen, AppJson.decodeFromString(Receipts.serializer(), AppJson.encodeToString(Receipts.serializer(), seen)))
    }

    @Test fun bothBlocksAreOptionalAndSurviveReload() {
        val initial = MainLayout.default(remoteTile = false)
        val blocks = listOf(MainItem.TRANSFER_HISTORY, MainItem.TRANSFER_SEND)
        assertTrue(blocks.none { it in initial })
        val edited = blocks.fold(initial) { layout, item -> layout.add(item) }
        val restored = requireNotNull(MainLayout.decode(edited.encode()))
        assertTrue(blocks.all { it in restored })
    }
}
