package io.github.bropines.tailscaled.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class PeerPingRefreshTest {
    @Test
    fun publishesEachSampleBeforeTheNodeFinishesMeasuring() = runBlocking {
        val relay = PeerPingState.Measured("180 ms", PeerPath.Derp("tok", null))
        val direct = PeerPingState.Measured("24 ms", PeerPath.Direct("192.0.2.12:41641"))
        val firstSample = CompletableDeferred<Unit>()
        val continueMeasuring = CompletableDeferred<Unit>()
        val samples = mutableListOf<Pair<Int, PeerPingState>>()
        var requests = 0
        val measurement = launch {
            measurePeerPingSeries(count = 5, intervalMillis = 1, measure = {
                if (requests++ == 0) relay else {
                    continueMeasuring.await()
                    direct
                }
            }) { count, ping ->
                samples += count to ping
                if (count == 1) firstSample.complete(Unit)
            }
        }

        withTimeout(5_000) { firstSample.await() }
        assertEquals(listOf(1 to relay), samples)
        continueMeasuring.complete(Unit)
        withTimeout(5_000) { measurement.join() }

        assertEquals(5, requests)
        assertEquals(listOf(1 to relay, 2 to direct, 3 to direct, 4 to direct, 5 to direct), samples)
    }

    @Test
    fun readsDuringAnUnfinishedBatchAndAfterItsLastResponse() = runBlocking {
        val twoReads = CompletableDeferred<Unit>()
        val finishBatch = CompletableDeferred<Unit>()
        var pinging = true
        val reads = mutableListOf<Boolean>()
        val refresh = launch {
            refreshPeerPathsDuringPing({ pinging }, intervalMillis = 1, followUpReads = 3) {
                reads += pinging
                if (reads.size == 2) {
                    twoReads.complete(Unit)
                    finishBatch.await()
                }
            }
        }

        withTimeout(5_000) { twoReads.await() }
        pinging = false
        finishBatch.complete(Unit)
        withTimeout(5_000) { refresh.join() }

        assertEquals(listOf(true, true, false, false, false), reads)
    }
}
