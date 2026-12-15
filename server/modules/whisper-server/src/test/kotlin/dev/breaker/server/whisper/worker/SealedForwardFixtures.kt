package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.SqliteDatabase
import dev.breaker.server.whisper.jobs.JobSql
import dev.breaker.server.whisper.jobs.SealedCopy
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation

/**
 * Answers call number i with answers[i], and every later call with [fallback]. Every copy it is given is
 * kept in [sent], in the order of the calls.
 */
internal class ScriptedHandOff(
    private val answers: List<HandOffAnswer>,
    private val fallback: HandOffAnswer = HandOffAnswer.DELIVERED,
) : SealedHandOff {
    val sent = ArrayList<SealedCopy>()

    override suspend fun send(copy: SealedCopy): HandOffAnswer {
        val index = sent.size
        sent.add(copy)
        return if (index < answers.size) answers[index] else fallback
    }
}

/** Throws [failure] on every call, the way a hand-off fails outside the intake's own answers. */
internal class ThrowingHandOff(private val failure: Throwable) : SealedHandOff {
    override suspend fun send(copy: SealedCopy): HandOffAnswer {
        throw failure
    }
}

/**
 * Lets the loop run [ticks] pauses, then holds the next pause until the test cancels the loop. Every
 * duration is recorded in [durations] before the hold, and [held] completes when the loop is held.
 */
internal class SealedGatedPause(private val ticks: Int) : Pause {
    val durations = ArrayList<Duration>()
    val held = CompletableDeferred<Unit>()

    override suspend fun pause(duration: Duration) {
        durations.add(duration)
        if (durations.size > ticks) {
            held.complete(Unit)
            awaitCancellation()
        }
    }
}

/** A time the test moves by hand, read by the loop through its nowMs function. */
internal class MutableNow(var ms: Long) {
    fun now(): Long = ms
}

internal object SealedForwardFixtures {
    /** A generous safety net, never the thing measured. */
    const val SAFETY_NET_MS: Long = 10_000L

    fun forwardId(n: Long): String = UUID(n, n).toString()

    fun copy(n: Long, account: Long = 1L, sealedText: String = "Zm9v".repeat(17)): SealedCopy =
        SealedCopy(forwardId(n), account, sealedText)

    /** Inserts one outbox row the way completeWithSealed does, in one transaction. */
    suspend fun insertRow(db: SqliteDatabase, copy: SealedCopy, createdAtMs: Long) {
        db.transaction { connection ->
            connection.prepareStatement(JobSql.INSERT_OUTBOX).use { statement ->
                statement.setString(1, copy.forwardId)
                statement.setLong(2, copy.accountId)
                statement.setString(3, copy.sealedB64)
                statement.setLong(4, createdAtMs)
                statement.executeUpdate()
            }
        }
    }
}
