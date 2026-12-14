package io.github.bropines.tailscaled.core

import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ServiceCommandsTest {
    private val worker = ArrayDeque<Runnable>()
    private val main = ArrayDeque<Runnable>()
    private val serial = Executor { worker.addLast(it) }
    private val commands = ServiceCommands(serial) { main.addLast(it) }
    private val gate = StartGate(serial)
    private val events = mutableListOf<String>()

    private fun drain() {
        while (worker.isNotEmpty()) worker.removeFirst().run()
        while (main.isNotEmpty()) main.removeFirst().run()
    }

    private fun start(name: String) {
        val ticket = commands.generation
        gate.request(this, ticket) {
            if (!commands.current(ticket)) return@request
            commands.post(ticket) { events.add("resume $name") }
            events.add("start $name")
        }
    }

    private fun restart(name: String) {
        commands.invalidate()
        commands.submit(commands.generation) { events.add("restart shutdown $name") }
        start(name)
    }

    @Test
    fun slowStopIsNeverSkippedAndAQueuedStartCanStillBeCancelled() {
        commands.shutdown { events.add("slow stop") }
        start("old")
        commands.invalidate()
        commands.shutdown { events.add("second stop") }
        start("new")
        start("duplicate")
        drain()
        assertEquals(listOf("slow stop", "second stop", "start new", "resume new"), events)
        assertFalse(gate.inFlight)
    }

    @Test
    fun stopSuppressesResumeAndDelayedApplyEvenAfterNewStart() {
        start("old")
        worker.removeFirst().run()
        val old = commands.generation
        commands.invalidate()
        commands.shutdown { events.add("stop") }
        start("new")
        commands.submit(old) { events.add("late apply") }
        drain()
        assertEquals(listOf("start old", "stop", "start new", "resume new"), events)
    }

    @Test
    fun onlyLatestQueuedRestartRuns() {
        restart("a")
        restart("b")
        drain()
        assertEquals(listOf("restart shutdown b", "start b", "resume b"), events)
    }

    @Test
    fun stopBetweenRestartShutdownAndLaunchWins() {
        restart("old")
        worker.removeFirst().run()
        commands.invalidate()
        commands.shutdown { events.add("stop") }
        drain()
        assertEquals(listOf("restart shutdown old", "stop"), events)
    }
}
