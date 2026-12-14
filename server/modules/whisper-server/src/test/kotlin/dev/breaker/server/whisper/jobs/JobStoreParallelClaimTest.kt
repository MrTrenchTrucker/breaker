package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * With room for more than one processing job (BREAKER_WHISPER_WORKERS above 1), a claim takes the
 * oldest queued job whose account has nothing processing, never more jobs than the room allows, and
 * never two jobs of one account at once. With the default room of one, the store behaves exactly
 * as before (JobStoreClaimTest).
 */
internal class JobStoreParallelClaimTest : TempDatabaseTest() {

    private val clock = MutableClock(JobFixtures.START)

    private fun processingCount(temp: dev.breaker.server.whisper.db.TempDatabase): Long =
        inTransaction(temp) { connection ->
            TestDatabases.longs(connection, "SELECT count(*) FROM jobs WHERE status = 'processing'").single()
        }

    @Test
    fun `two accounts' jobs are claimed together when there is room for two`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock, maxProcessing = 2)
        runBlocking {
            val a = store.enqueue(1L, JobFixtures.audio(1))
            val b = store.enqueue(2L, JobFixtures.audio(2))
            store.enqueue(3L, JobFixtures.audio(3))

            assertEquals("whisper-server: the first claim takes the oldest", a, store.claimNext()!!.job.id)
            assertEquals("whisper-server: the second claim takes the next account's job", b, store.claimNext()!!.job.id)
            assertNull("whisper-server: a third claim must wait while two are processing", store.claimNext())
        }
        assertEquals("whisper-server: never more processing than the room", 2L, processingCount(temp))
    }

    @Test
    fun `an account's second job waits for its first and a later job of another account goes ahead`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock, maxProcessing = 2)
        runBlocking {
            val first = store.enqueue(1L, JobFixtures.audio(1))
            val sameAccount = store.enqueue(1L, JobFixtures.audio(2))
            val other = store.enqueue(2L, JobFixtures.audio(3))

            assertEquals("whisper-server: the oldest job is claimed first", first, store.claimNext()!!.job.id)
            assertEquals(
                "whisper-server: the same account's second job is skipped; the other account's goes",
                other,
                store.claimNext()!!.job.id,
            )
            store.complete(other, "done")
            assertNull("whisper-server: the same account's job still waits for its first", store.claimNext())

            store.complete(first, "done")
            assertEquals("whisper-server: once the first is done the second runs", sameAccount, store.claimNext()!!.job.id)
        }
    }

    @Test
    fun `an account's jobs start in the order they were sent`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock, maxProcessing = 4)
        val started = ArrayList<Long>()
        runBlocking {
            val ids = (1..4).map { seed -> store.enqueue(7L, JobFixtures.audio(seed)) }
            while (started.size < ids.size) {
                val claim = store.claimNext()!!
                assertNull("whisper-server: one account never has two jobs processing", store.claimNext())
                started.add(claim.job.id)
                store.complete(claim.job.id, "done")
            }
            assertEquals("whisper-server: one account's jobs start oldest first", ids, started)
        }
    }

    @Test
    fun `eight claims at once never take more than the room nor two jobs of one account`() {
        val temp = openTemp()
        val first = JobFixtures.store(temp, clock, maxProcessing = 3)
        val second = JobFixtures.store(temp, clock, maxProcessing = 3)
        runBlocking {
            for (seed in 1..8) {
                first.enqueue((seed % 4).toLong() + 1L, JobFixtures.audio(seed))
            }
        }

        val claims = runBlocking {
            withTimeout(30_000L) {
                coroutineScope {
                    val calls: List<Deferred<ClaimedJob?>> = (0 until 8).map { index ->
                        val store = if (index % 2 == 0) first else second
                        async(Dispatchers.Default) { store.claimNext() }
                    }
                    calls.awaitAll()
                }
            }
        }

        val taken = claims.filterNotNull()
        assertEquals("whisper-server: exactly the room of three may be claimed", 3, taken.size)
        assertEquals(
            "whisper-server: no account may have two jobs processing",
            taken.size,
            taken.map { claim -> claim.job.ownerAccountId }.toSet().size,
        )
        assertEquals("whisper-server: three jobs processing in the database", 3L, processingCount(temp))
    }

    @Test
    fun `a room of one keeps strict order across accounts`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock, maxProcessing = 1)
        runBlocking {
            val a = store.enqueue(1L, JobFixtures.audio(1))
            val b = store.enqueue(1L, JobFixtures.audio(2))
            val c = store.enqueue(2L, JobFixtures.audio(3))
            val order = ArrayList<Long>()
            repeat(3) {
                val claim = store.claimNext()!!
                assertNull("whisper-server: with a room of one nothing else may start", store.claimNext())
                order.add(claim.job.id)
                store.complete(claim.job.id, "done")
            }
            assertEquals("whisper-server: strict creation order with a room of one", listOf(a, b, c), order)
        }
    }
}
