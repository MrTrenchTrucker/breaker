package dev.breaker.dictation.wiring

import dev.breaker.dictation.ExitRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeStartExitTest {

    private fun record(reason: Int, at: Long): ExitRecord = ExitRecord(
        reason = reason,
        reasonName = "",
        status = 0,
        importance = 0,
        description = null,
        timestampMillis = at,
        pssKb = 0L,
        rssKb = 0L,
        trace = null,
    )

    @Test
    fun `below API 30 the exit history is not read and every early death counts`() {
        val verdict = previousExitFor(
            sdk = 29,
            lookup = { throw AssertionError("the exit history must not be read below API 30") },
            launchedAt = 1_000L,
            startedAt = 5_000L,
        )
        assertEquals(PreviousExit.Unsupported, verdict)
    }

    @Test
    fun `on API 30 a lookup that throws counts nothing`() {
        val verdict = previousExitFor(
            sdk = 30,
            lookup = { throw IllegalStateException("lookup failed") },
            launchedAt = 1_000L,
            startedAt = 5_000L,
        )
        assertTrue(verdict is PreviousExit.Unrecorded)
    }

    @Test
    fun `an exit record from before the previous launch is not used`() {
        val verdict = matchPreviousExit(listOf(record(EXIT_CRASH, 500L)), launchedAt = 1_000L, startedAt = 5_000L)
        assertTrue(verdict is PreviousExit.Unrecorded)
    }

    @Test
    fun `the record of the previous launch is matched by time and a later record is skipped`() {
        val verdict = matchPreviousExit(
            listOf(record(EXIT_CRASH, 7_000L), record(EXIT_USER_REQUESTED, 3_000L)),
            launchedAt = 1_000L,
            startedAt = 5_000L,
        )
        assertEquals(PreviousExit.Recorded(EXIT_USER_REQUESTED), verdict)
    }

    @Test
    fun `without a launch time no record is matched`() {
        val verdict = matchPreviousExit(listOf(record(EXIT_CRASH, 3_000L)), launchedAt = null, startedAt = 5_000L)
        assertTrue(verdict is PreviousExit.Unrecorded)
    }

    @Test
    fun `on API 30 a matching record gives its reason`() {
        val verdict = previousExitFor(
            sdk = 30,
            lookup = { listOf(record(EXIT_CRASH_NATIVE, 3_000L)) },
            launchedAt = 1_000L,
            startedAt = 5_000L,
        )
        assertEquals(PreviousExit.Recorded(EXIT_CRASH_NATIVE), verdict)
    }
}
