package dev.breaker.server.whisper

import dev.breaker.server.whisper.config.WhisperConfig
import dev.breaker.server.whisper.db.TempDatabase
import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.JobSql
import dev.breaker.server.whisper.jobs.SealedCopy
import dev.breaker.server.whisper.jobs.SealedOutbox
import dev.breaker.server.whisper.worker.HandOffAnswer
import dev.breaker.server.whisper.worker.Pause
import dev.breaker.server.whisper.worker.SealedHandOff
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

private const val NOW_MS: Long = 1_700_000_000_000L
private const val SAFETY_NET_MS: Long = 10_000L

/**
 * buildSealedForwardLoop takes the retention and the retry interval from the configuration and gives the
 * loop the port it is handed. The two values reach the loop only through the builder, so a builder that
 * wires seconds as milliseconds, or swaps the two values, turns these tests red.
 */
internal class SealedForwardWiringTest : TempDatabaseTest() {

    private val sealed68: String = "Zm9v".repeat(17)

    private fun forward(n: Long): String = UUID(n, n).toString()

    private fun copy(n: Long): SealedCopy = SealedCopy(forward(n), 1L, sealed68)

    // Retention 120 s and retry 7 s: the two values are different, so a swap shows.
    private fun config(): WhisperConfig = WhisperConfig(
        bindAddress = "127.0.0.1",
        port = 8080,
        databasePath = "/tmp/whisper-sealed-wiring.db",
        forwarderBaseUrl = "http://whisper-x:9000",
        syncApiBaseUrl = "http://sync-api:8081",
        syncApiServiceKey = "svc-key",
        sealedRetentionSeconds = 120,
        sealedRetrySeconds = 7,
    )

    private fun clockAt(ms: Long): Clock = Clock.fixed(Instant.ofEpochMilli(ms), ZoneOffset.UTC)

    private suspend fun insertRow(temp: TempDatabase, copy: SealedCopy, createdAtMs: Long) {
        temp.db.transaction { connection ->
            connection.prepareStatement(JobSql.INSERT_OUTBOX).use { statement ->
                statement.setString(1, copy.forwardId)
                statement.setLong(2, copy.accountId)
                statement.setString(3, copy.sealedB64)
                statement.setLong(4, createdAtMs)
                statement.executeUpdate()
            }
        }
    }

    /** Answers [answer] to every copy and records each copy it is given. */
    private class RecordingHandOff(private val answer: HandOffAnswer) : SealedHandOff {
        val sent = ArrayList<SealedCopy>()

        override suspend fun send(copy: SealedCopy): HandOffAnswer {
            sent.add(copy)
            return answer
        }
    }

    /** Records each pause and holds the loop at the [ticks]th one until it is cancelled. */
    private class GatedPause(private val ticks: Int) : Pause {
        val durations = ArrayList<Duration>()
        val held = CompletableDeferred<Unit>()

        override suspend fun pause(duration: Duration) {
            durations.add(duration)
            if (durations.size == ticks) {
                held.complete(Unit)
                awaitCancellation()
            }
        }
    }

    @Test
    fun `one pass of the built loop drops a row created 121 seconds before the clock and keeps one created 119 seconds before`() = runBlocking {
        val temp = openTemp()
        insertRow(temp, copy(1L), NOW_MS - 121_000L)
        insertRow(temp, copy(2L), NOW_MS - 119_000L)
        val handOff = RecordingHandOff(HandOffAnswer.UNAVAILABLE)
        val loop = buildSealedForwardLoop(temp.db, config(), clockAt(NOW_MS), GatedPause(ticks = 1), handOff)

        loop.passOnce()

        assertEquals(
            "whisper-server: the row past the 120 s retention is dropped before the read, so only the young copy is handed off",
            listOf(forward(2L)),
            handOff.sent.map { it.forwardId },
        )
        assertEquals(
            "whisper-server: the young row stays after an unavailable answer",
            listOf(forward(2L)),
            SealedOutbox(temp.db).oldest(10).map { it.copy.forwardId },
        )
    }

    @Test
    fun `the built loop hands the stored copy to the port it is given`() = runBlocking {
        val temp = openTemp()
        insertRow(temp, copy(3L), NOW_MS - 1_000L)
        val handOff = RecordingHandOff(HandOffAnswer.DELIVERED)
        val loop = buildSealedForwardLoop(temp.db, config(), clockAt(NOW_MS), GatedPause(ticks = 1), handOff)

        loop.passOnce()

        assertEquals("whisper-server: the port receives the one copy", 1, handOff.sent.size)
        val received = handOff.sent.single()
        assertEquals("whisper-server: the forward id of the copy", forward(3L), received.forwardId)
        assertEquals("whisper-server: the account id of the copy", 1L, received.accountId)
        assertEquals("whisper-server: the sealed text of the copy is the stored text", sealed68, received.sealedB64)
        assertEquals("whisper-server: a delivered row is removed from the outbox", 0, SealedOutbox(temp.db).count())
    }

    @Test
    fun `run waits the configured retry of seven seconds after its first pass`() = runBlocking {
        val temp = openTemp()
        val pause = GatedPause(ticks = 1)
        val loop = buildSealedForwardLoop(temp.db, config(), clockAt(NOW_MS), pause, RecordingHandOff(HandOffAnswer.DELIVERED))

        val job = launch { loop.run() }
        withTimeout(SAFETY_NET_MS) { pause.held.await() }
        job.cancel()
        withTimeout(SAFETY_NET_MS) { job.join() }

        assertEquals(
            "whisper-server: the first wait of run is the configured retry, 7 seconds",
            listOf(Duration.ofSeconds(7)),
            pause.durations,
        )
    }
}
