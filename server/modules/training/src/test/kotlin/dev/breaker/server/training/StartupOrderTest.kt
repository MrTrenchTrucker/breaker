package dev.breaker.server.training

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/** The start-up order: the interrupted jobs are ended, the spool is swept once, then the worker starts. */
class StartupOrderTest {

    @Test
    fun recover_then_sweep_exactly_once_then_the_worker_start() = runBlocking {
        val calls = CopyOnWriteArrayList<String>()
        runStartup(
            recover = {
                calls.add("recover")
                0
            },
            sweep = { calls.add("sweep") },
            startWorker = { calls.add("start") },
        )
        assertEquals("the sweep must run once, between the recovery and the worker start", listOf("recover", "sweep", "start"), calls.toList())
    }

    @Test
    fun a_sweep_that_throws_stops_the_start_before_the_worker_starts() = runBlocking {
        val calls = CopyOnWriteArrayList<String>()
        try {
            runStartup(
                recover = {
                    calls.add("recover")
                    0
                },
                sweep = {
                    calls.add("sweep")
                    throw IllegalStateException("the sweep failed")
                },
                startWorker = { calls.add("start") },
            )
            fail("the sweep's exception must reach the caller")
        } catch (_: IllegalStateException) {
            // expected: runStartup does not catch it
        }
        assertEquals("the worker must not start after a failed sweep", listOf("recover", "sweep"), calls.toList())
    }
}
