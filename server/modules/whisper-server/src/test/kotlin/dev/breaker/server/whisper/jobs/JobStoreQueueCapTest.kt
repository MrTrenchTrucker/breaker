package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.config.WhisperConfig
import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TestDatabases
import dev.breaker.server.whisper.buildJobStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** The queue cap on enqueue: the total of queued jobs and the queued jobs of one account. */
internal class JobStoreQueueCapTest {

    private val opened = ArrayList<TempDatabase>()

    @After
    fun closeDatabases() {
        for (temp in opened) {
            temp.close()
        }
    }

    private fun openTemp(): TempDatabase {
        val temp = TestDatabases.openTemp()
        opened.add(temp)
        return temp
    }

    private fun countJobs(temp: TempDatabase): Long = runBlocking {
        temp.db.transaction { connection -> TestDatabases.longs(connection, "SELECT count(*) FROM jobs").single() }
    }

    @Test
    fun `the total queue cap refuses the enqueue that would pass it and leaves no row`() {
        val temp = openTemp()
        val store = JobStore(temp.db, MutableClock(JobFixtures.START), maxQueuedJobs = 2)
        runBlocking {
            store.enqueue(1L, JobFixtures.audio(1))
            store.enqueue(2L, JobFixtures.audio(2))
            val failure = TestDatabases.expectFailure<QueueFullException>("an enqueue past the total cap") {
                store.enqueue(3L, JobFixtures.audio(3))
            }
            assertNotNull("whisper-server: the refusal must carry a message", failure.message)
            assertEquals("whisper-server: the total cap is the one named", QueueCap.TOTAL, failure.cap)
        }
        assertEquals("whisper-server: a refused enqueue leaves no row", 2L, countJobs(temp))
    }

    @Test
    fun `the per account cap refuses a further queued job of the same account and lets another account in`() {
        val temp = openTemp()
        val store = JobStore(temp.db, MutableClock(JobFixtures.START), maxQueuedJobsPerAccount = 1)
        runBlocking {
            store.enqueue(1L, JobFixtures.audio(1))
            val failure = TestDatabases.expectFailure<QueueFullException>("a further queued job of the same account") {
                store.enqueue(1L, JobFixtures.audio(2))
            }
            assertEquals("whisper-server: the account cap is the one named", QueueCap.PER_ACCOUNT, failure.cap)
            store.enqueue(2L, JobFixtures.audio(3))
        }
        assertEquals("whisper-server: the refused job leaves no row and the other account's job is stored", 2L, countJobs(temp))
    }

    @Test
    fun `a claimed job does not count toward the queue cap`() {
        val temp = openTemp()
        val store = JobStore(temp.db, MutableClock(JobFixtures.START), maxQueuedJobs = 1)
        runBlocking {
            store.enqueue(1L, JobFixtures.audio(1))
            val claim = store.claimNext()
            assertNotNull("whisper-server: the queued job must be claimable", claim)
            store.enqueue(1L, JobFixtures.audio(2))
        }
        assertEquals("whisper-server: the processing job and the new queued job", 2L, countJobs(temp))
    }

    @Test
    fun `the queue caps from the configuration reach the store that main builds`() {
        val temp = openTemp()
        val config = WhisperConfig.fromEnv(
            mapOf(
                "BREAKER_WHISPER_PORT" to "8080",
                "BREAKER_WHISPER_DB" to "/tmp/test.db",
                "BREAKER_WHISPER_FORWARDER_URL" to "http://localhost:9000",
                "BREAKER_WHISPER_SYNC_API_URL" to "http://localhost:8081",
                "BREAKER_WHISPER_SYNC_API_SERVICE_KEY" to "svc-key",
                WhisperConfig.ENV_MAX_QUEUED_JOBS to "1",
            ),
        )
        val store = buildJobStore(temp.db, config, MutableClock(JobFixtures.START))
        runBlocking {
            store.enqueue(1L, JobFixtures.audio(1))
            TestDatabases.expectFailure<QueueFullException>("a job past the configured total cap") {
                store.enqueue(2L, JobFixtures.audio(2))
            }
        }
        assertEquals("whisper-server: the job past the configured cap leaves no row", 1L, countJobs(temp))
    }
}
