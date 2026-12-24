package dev.breaker.server.syncapi.status

import dev.breaker.server.syncapi.admin.ForwarderState
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CHECK_URL = "http://whisper.test/health/forwarder"

/** The kept answer of [ForwarderStatus], played through injected ports: no socket, no sleep. */
internal class ForwarderStatusTest {

    private class StepClock(var nowMs: Long) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
    }

    private val clock = StepClock(1_000_000)
    private val calls = AtomicInteger(0)

    /** Answers [answers] one after the other, one per question. */
    private fun statusOf(vararg answers: ForwarderState) =
        ForwarderStatus(CHECK_URL, { answers[calls.getAndIncrement()] }, clock)

    @Test
    fun `each state is passed on as it is`() {
        for (state in ForwarderState.entries) {
            val status = ForwarderStatus(CHECK_URL, { state }, clock)
            assertEquals("sync-api: $state", state, runBlocking { status.state() })
        }
    }

    @Test
    fun `the check is asked with the given url`() {
        val asked = ArrayList<String>()
        val status = ForwarderStatus(CHECK_URL, { url -> asked.add(url); ForwarderState.REACHABLE }, clock)
        runBlocking { status.state() }
        assertEquals("sync-api: the url", listOf(CHECK_URL), asked)
    }

    @Test
    fun `an answer is kept until 1 ms before ten seconds have passed`() {
        val status = statusOf(ForwarderState.NOT_REACHABLE, ForwarderState.REACHABLE)
        runBlocking {
            status.state()
            clock.nowMs += 9_999
            assertEquals("sync-api: the kept answer", ForwarderState.NOT_REACHABLE, status.state())
        }
        assertEquals("sync-api: one question", 1, calls.get())
    }

    @Test
    fun `it is asked again when ten seconds have passed`() {
        val status = statusOf(ForwarderState.NOT_REACHABLE, ForwarderState.REACHABLE)
        runBlocking {
            status.state()
            clock.nowMs += 10_000
            assertEquals("sync-api: a new answer", ForwarderState.REACHABLE, status.state())
        }
        assertEquals("sync-api: two questions", 2, calls.get())
    }

    @Test
    fun `a clock that is set back does not keep an answer`() {
        val status = statusOf(ForwarderState.NOT_REACHABLE, ForwarderState.REACHABLE)
        runBlocking {
            status.state()
            clock.nowMs -= 3_600_000
            assertEquals("sync-api: a new answer", ForwarderState.REACHABLE, status.state())
        }
    }

    @Test
    fun `forget makes the next ask a new question`() {
        val status = statusOf(ForwarderState.REACHABLE, ForwarderState.SWITCHED_OFF)
        runBlocking {
            status.state()
            status.forget()
            assertEquals("sync-api: a new answer", ForwarderState.SWITCHED_OFF, status.state())
            assertEquals("sync-api: and that one is kept", ForwarderState.SWITCHED_OFF, status.state())
        }
        assertEquals("sync-api: two questions", 2, calls.get())
    }

    // The setting changed while the question ran: its answer may be about the service that is replaced.
    @Test(timeout = 20_000)
    fun `an answer to a question from before forget is not kept`() {
        val gate = CompletableDeferred<Unit>()
        val status = ForwarderStatus(
            CHECK_URL,
            {
                if (calls.incrementAndGet() == 1) {
                    gate.await()
                    ForwarderState.REACHABLE
                } else {
                    ForwarderState.SWITCHED_OFF
                }
            },
            clock,
        )
        runBlocking {
            val first = async { status.state() }
            yield()
            assertEquals("sync-api: control, the first question runs", 1, calls.get())
            status.forget()
            gate.complete(Unit)
            first.await()
            assertEquals("sync-api: the next ask", ForwarderState.SWITCHED_OFF, status.state())
        }
    }

    // The first question hangs. The second caller stands behind it for half of its time, and a save in between makes the
    // first answer worthless, so the second caller asks for itself: with the time it has left, not with a new three seconds.
    @Test(timeout = 30_000)
    fun `a caller behind a hanging question does not wait longer when a save drops the answer`() {
        val status = ForwarderStatus(
            CHECK_URL,
            { if (calls.incrementAndGet() <= 2) awaitCancellation() else ForwarderState.REACHABLE },
            clock,
        )
        runBlocking {
            val first = async { status.state() }
            delay(1_500L)
            assertEquals("sync-api: control, the first question runs", 1, calls.get())
            status.forget()
            val startedNs = System.nanoTime()
            assertEquals("sync-api: the second caller", ForwarderState.NOT_REACHABLE, status.state())
            val tookMs = (System.nanoTime() - startedNs) / 1_000_000
            assertTrue("sync-api: three seconds and not four and a half, took $tookMs ms", tookMs < 4_000)
            assertEquals("sync-api: the first caller", ForwarderState.NOT_REACHABLE, first.await())
            assertEquals("sync-api: the second caller asked for itself", 2, calls.get())
            assertEquals("sync-api: a question cut short says nothing about the service", ForwarderState.REACHABLE, status.state())
        }
    }

    @Test
    fun `an exception reads as not reachable and is kept`() {
        val status = ForwarderStatus(CHECK_URL, { calls.incrementAndGet(); throw IllegalStateException("refused") }, clock)
        runBlocking {
            assertEquals(ForwarderState.NOT_REACHABLE, status.state())
            assertEquals(ForwarderState.NOT_REACHABLE, status.state())
        }
        assertEquals("sync-api: one question", 1, calls.get())
    }

    @Test
    fun `a cancellation is passed on and keeps nothing`() {
        var cancelled = true
        val status = ForwarderStatus(
            CHECK_URL,
            { calls.incrementAndGet(); if (cancelled) throw CancellationException("stop") else ForwarderState.REACHABLE },
            clock,
        )
        val outcome = runBlocking {
            try {
                status.state()
                "returned"
            } catch (stopped: CancellationException) {
                "cancelled"
            }
        }
        assertEquals("sync-api: passed on", "cancelled", outcome)
        cancelled = false
        assertEquals("sync-api: the next ask", ForwarderState.REACHABLE, runBlocking { status.state() })
        assertEquals("sync-api: two questions", 2, calls.get())
    }

    @Test(timeout = 20_000)
    fun `callers that arrive together share one question`() {
        val gate = CompletableDeferred<Unit>()
        val status = ForwarderStatus(CHECK_URL, { calls.incrementAndGet(); gate.await(); ForwarderState.KEY_REFUSED }, clock)
        val answers = runBlocking {
            val asked = (1..5).map { async { status.state() } }
            yield()
            gate.complete(Unit)
            asked.awaitAll()
        }
        assertEquals("sync-api: every caller gets the answer", List(5) { ForwarderState.KEY_REFUSED }, answers)
        assertEquals("sync-api: one question", 1, calls.get())
    }
}
