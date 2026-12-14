package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A job's language travels from the enqueue to the claim, survives a restart while the job is
 * unfinished, and is gone once the job is done or failed (it is only needed for the forward).
 */
internal class JobStoreLanguageTest : TempDatabaseTest() {

    private val clock = MutableClock(JobFixtures.START)

    private fun languageRows(temp: TempDatabase): Long =
        inTransaction(temp) { connection -> TestDatabases.longs(connection, "SELECT count(*) FROM job_languages").single() }

    @Test
    fun `the claim carries the language the job was enqueued with`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking { store.enqueue(1L, JobFixtures.audio(1), "fr") }

        val claim = runBlocking { store.claimNext() }!!

        assertEquals("whisper-server: the claimed job must carry its language", "fr", claim.language)
    }

    @Test
    fun `a job enqueued without a language is claimed without one and stores no row`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking { store.enqueue(1L, JobFixtures.audio(1)) }

        assertEquals("whisper-server: no language row for a job without a language", 0L, languageRows(temp))
        assertNull("whisper-server: the claim must carry no language", runBlocking { store.claimNext() }!!.language)
    }

    @Test
    fun `each job keeps its own language`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val first = runBlocking { JobFixtures.claimedWithLanguage(store, "de") }
        runBlocking { store.complete(first.job.id, "done") }
        runBlocking { store.enqueue(2L, JobFixtures.audio(2), "es") }

        assertEquals("whisper-server: the second job must carry its own language", "es", runBlocking { store.claimNext() }!!.language)
    }

    @Test
    fun `the language is removed when the job completes`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val claim = runBlocking { JobFixtures.claimedWithLanguage(store, "nl") }

        runBlocking { store.complete(claim.job.id, "result") }

        assertEquals("whisper-server: a done job keeps no language row", 0L, languageRows(temp))
    }

    @Test
    fun `the language is removed when the job fails`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val claim = runBlocking { JobFixtures.claimedWithLanguage(store, "nl") }

        runBlocking { store.fail(claim.job.id, "the service failed") }

        assertEquals("whisper-server: a failed job keeps no language row", 0L, languageRows(temp))
    }

    @Test
    fun `a restart requeues an interrupted job with its language and fails an exhausted one without it`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        val exhausted = runBlocking { JobFixtures.claimedWithLanguage(store, "it") }
        repeat(JobPolicy.MAX_ATTEMPTS - 1) { runBlocking { store.beginRetryAttempt(exhausted.job.id) } }
        runBlocking { store.recoverInterrupted() }
        val interrupted = runBlocking { JobFixtures.claimedWithLanguage(store, "pt", owner = 2L) }

        val again = reopen(temp)
        val restarted = JobFixtures.store(again, clock)
        runBlocking { restarted.recoverInterrupted() }

        assertEquals("whisper-server: only the requeued job keeps a language row", 1L, languageRows(again))
        val claim = runBlocking { restarted.claimNext() }!!
        assertEquals("whisper-server: the requeued job is the one claimed", interrupted.job.id, claim.job.id)
        assertEquals("whisper-server: the requeued job keeps its language", "pt", claim.language)
    }
}
