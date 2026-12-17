package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The room for processing jobs is accepted from 1 to 16 and refused outside that range. */
internal class JobStoreMaxProcessingRangeTest : TempDatabaseTest() {

    private val clock = MutableClock(JobFixtures.START)

    private fun refusalOf(maxProcessing: Int): IllegalArgumentException {
        val temp = openTemp()
        return TestDatabases.expectFailure<IllegalArgumentException>("a room of $maxProcessing") {
            JobFixtures.store(temp, clock, maxProcessing = maxProcessing)
        }
    }

    private fun processingCount(temp: TempDatabase): Long =
        inTransaction(temp) { connection ->
            TestDatabases.longs(connection, "SELECT count(*) FROM jobs WHERE status = 'processing'").single()
        }

    @Test
    fun `a room of 17 processing jobs is refused and the message names the range 1 to 16`() {
        val failure = refusalOf(17)

        assertTrue(
            "whisper-server: the refusal must name the range 1..16 and the value 17, was: ${failure.message}",
            failure.message.orEmpty().contains("must be 1..16, was 17"),
        )
    }

    @Test
    fun `a room of 0 processing jobs is refused and the message names the range 1 to 16`() {
        val failure = refusalOf(0)

        assertTrue(
            "whisper-server: the refusal must name the range 1..16 and the value 0, was: ${failure.message}",
            failure.message.orEmpty().contains("must be 1..16, was 0"),
        )
    }

    @Test
    fun `a room of 16 is accepted and lets exactly 16 jobs process at once`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock, maxProcessing = 16)
        var taken = 0
        runBlocking {
            for (owner in 1..17) {
                store.enqueue(owner.toLong(), JobFixtures.audio(owner))
            }
            repeat(17) {
                if (store.claimNext() != null) {
                    taken += 1
                }
            }
        }

        assertEquals("whisper-server: a room of 16 must let exactly 16 jobs start, the 17th must wait", 16, taken)
        assertEquals("whisper-server: 16 jobs must be processing in the database", 16L, processingCount(temp))
    }

    @Test
    fun `a room of 1 is accepted and lets one job process at a time`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock, maxProcessing = 1)
        runBlocking {
            store.enqueue(1L, JobFixtures.audio(1))
            store.enqueue(2L, JobFixtures.audio(2))

            assertNotNull("whisper-server: the first claim with a room of one must find a job", store.claimNext())
            assertNull("whisper-server: a second claim with a room of one must wait", store.claimNext())
        }
        assertEquals("whisper-server: one job must be processing with a room of one", 1L, processingCount(temp))
    }
}
