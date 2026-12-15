package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.db.TestDatabases
import java.sql.Connection
import java.time.Duration
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class JobStoreSealTargetTest : TempDatabaseTest() {

    private val clock = MutableClock(JobFixtures.START)
    private val key: String = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val refusedMessage = "whisper-server: the seal target must be a 44-character base64 key"

    private suspend fun <T> raw(temp: TempDatabase, block: (Connection) -> T): T = temp.db.transaction(block)

    private suspend fun rowCount(temp: TempDatabase, table: String): Long =
        raw(temp) { connection -> TestDatabases.longs(connection, "SELECT count(*) FROM $table").single() }

    @Test
    fun `a seal target given at enqueue is read back by sealTarget`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = store.enqueue(1L, JobFixtures.audio(1), null, key)

            assertEquals("whisper-server: the seal target read back", key, store.sealTarget(id))
        }
    }

    @Test
    fun `a job enqueued without a target has no seal target`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = store.enqueue(1L, JobFixtures.audio(1))

            assertNull("whisper-server: a job without a target has no seal target", store.sealTarget(id))
            assertEquals("whisper-server: no seal target row without a target", 0L, rowCount(temp, "job_seal_targets"))
        }
    }

    @Test
    fun `a seal target of the wrong length is refused and leaves no job row`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            for (bad in listOf("", "A".repeat(43), "A".repeat(45))) {
                val failure = TestDatabases.expectFailure<IllegalArgumentException>("a seal target of ${bad.length} characters") {
                    store.enqueue(1L, JobFixtures.audio(1), null, bad)
                }
                assertEquals("whisper-server: the refusal message", refusedMessage, failure.message)
            }

            assertEquals("whisper-server: a refused enqueue must leave no job row", 0L, rowCount(temp, "jobs"))
            assertEquals("whisper-server: a refused enqueue must leave no target row", 0L, rowCount(temp, "job_seal_targets"))
        }
    }

    @Test
    fun `language and seal target are both stored for one job`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = store.enqueue(1L, JobFixtures.audio(1), "fr", key)

            assertEquals("whisper-server: one language row", 1L, rowCount(temp, "job_languages"))
            assertEquals("whisper-server: one seal target row", 1L, rowCount(temp, "job_seal_targets"))
            assertEquals("whisper-server: the seal target of the job", key, store.sealTarget(id))
            assertEquals("whisper-server: the claim carries the language", "fr", store.claimNext()!!.language)
        }
    }

    @Test
    fun `sealTarget of an unknown id is null`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            assertNull("whisper-server: an unknown id has no seal target", store.sealTarget(99L))
        }
    }

    @Test
    fun `a seal target is removed with its job once the result window has passed`() {
        val temp = openTemp()
        val store = JobFixtures.store(temp, clock)
        runBlocking {
            val id = store.enqueue(1L, JobFixtures.audio(1), null, key)
            store.claimNext()
            store.complete(id, "result text")
            assertEquals("whisper-server: the target stays while the job is finished but not purged", 1L, rowCount(temp, "job_seal_targets"))

            clock.advance(Duration.ofMillis(JobPolicy.RESULT_WINDOW_MS))
            assertEquals("whisper-server: the purge must delete the finished job", 1, store.purgeFinished())

            assertEquals("whisper-server: the target must go with its purged job", 0L, rowCount(temp, "job_seal_targets"))
        }
    }
}
