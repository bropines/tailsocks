package io.github.bropines.tailscaled.core

import java.util.concurrent.Executor

/**
 * Starts, settings and shutdown share the process-wide serial executor. Only main
 * advances the generation. A worker can check it again after blocking, and a
 * delayed callback checks it on main, where it cannot race the next command.
 */
internal class ServiceCommands(private val worker: Executor, private val main: Executor) {
    @Volatile var generation = 0
        private set

    fun invalidate() {
        generation++
    }

    fun current(ticket: Int) = ticket == generation

    fun submit(ticket: Int, block: () -> Unit) {
        worker.execute { if (current(ticket)) block() }
    }

    fun post(ticket: Int, block: () -> Unit) {
        main.execute { if (current(ticket)) block() }
    }

    // A subsequent START must wait for this, even if shutdown takes longer than su's timeout.
    fun shutdown(block: () -> Unit) {
        worker.execute { block() }
    }
}
