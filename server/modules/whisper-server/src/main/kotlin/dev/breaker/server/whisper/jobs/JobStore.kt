package dev.breaker.server.whisper.jobs

import dev.breaker.server.whisper.db.SqliteDatabase
import java.sql.Connection
import java.sql.ResultSet
import java.time.Clock
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

internal class JobStore(
    private val db: SqliteDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val resultTtlMs: Long = JobPolicy.RESULT_WINDOW_MS,
    private val maxProcessing: Int = 1,
    private val positionCap: Int = POSITION_CAP,
    private val maxQueuedJobs: Int = NO_QUEUE_CAP,
    private val maxQueuedJobsPerAccount: Int = NO_QUEUE_CAP,
) : JobStoreOps {
    init {
        require(maxProcessing in 1..MAX_PROCESSING_LIMIT) {
            "whisper-server: the room for processing jobs must be 1..$MAX_PROCESSING_LIMIT, was $maxProcessing"
        }
        require(positionCap in 1..100_000) {
            "whisper-server: positionCap must be 1..100000, was $positionCap"
        }
        require(maxQueuedJobs >= 1) { "whisper-server: the total queue cap must be at least 1, got $maxQueuedJobs" }
        require(maxQueuedJobsPerAccount >= 1) {
            "whisper-server: the per account queue cap must be at least 1, got $maxQueuedJobsPerAccount"
        }
    }

    private class State(val status: JobStatus, val attempts: Int)

    // cleared tells the caller, after the transaction, whether a result was removed.
    private class FetchOutcome(val poll: JobPoll, val cleared: Boolean)

    private class Recovery(val failed: Int, val requeued: Int)

    // Sealed copies refused by the outbox row cap since the last drain; the worker reads and
    // resets it (takeSealedCapRefusals), so a refusal is visible without ever naming a copy.
    private val sealedCapRefusals = AtomicLong(0)

    private val accounts = AccountErase(db)

    suspend fun eraseAccount(accountId: Long, forGood: Boolean): Boolean = accounts.erase(accountId, forGood)

    override suspend fun stillThere(jobId: Long): Boolean = db.transaction { readState(it, jobId) != null }

    suspend fun enqueue(
        ownerAccountId: Long,
        audio: ByteArray,
        language: String? = null,
        sealTarget: String? = null,
    ): Long {
        require(audio.isNotEmpty()) { "whisper-server: the audio is empty" }
        require(sealTarget == null || sealTarget.length == 44) {
            "whisper-server: the seal target must be a 44-character base64 key"
        }
        require(sealTarget == null || SealTargetKey.isCanonical(sealTarget)) {
            "whisper-server: the seal target must be the canonical base64 of 32 bytes"
        }
        val nowMs = clock.millis()
        return db.transaction<Long> { connection ->
            // The caps are read and the row written in one write-locked transaction, so no number of
            // enqueues can pass a cap together. A refused enqueue writes nothing.
            accounts.refuseGone(ownerAccountId)
            if (countWithStatus(connection, JobStatus.QUEUED) >= maxQueuedJobs) {
                throw QueueFullException(QueueCap.TOTAL, "whisper-server: the queue is full")
            }
            if (countWithStatusForAccount(connection, JobStatus.QUEUED, ownerAccountId) >= maxQueuedJobsPerAccount) {
                throw QueueFullException(QueueCap.PER_ACCOUNT, "whisper-server: this account has too many queued jobs")
            }
            connection.prepareStatement(JobSql.INSERT).use { statement ->
                statement.setLong(1, ownerAccountId)
                statement.setString(2, JobStatus.QUEUED.dbValue)
                statement.setLong(3, nowMs)
                statement.setBytes(4, audio)
                statement.executeUpdate()
            }
            val id = readLastInsertId(connection)
            if (language != null) {
                connection.prepareStatement(JobSql.INSERT_LANGUAGE).use { statement ->
                    statement.setLong(1, id)
                    statement.setString(2, language)
                    statement.executeUpdate()
                }
            }
            if (sealTarget != null) {
                connection.prepareStatement(JobSql.INSERT_SEAL_TARGET).use { statement ->
                    statement.setLong(1, id)
                    statement.setString(2, sealTarget)
                    statement.executeUpdate()
                }
            }
            id
        }
    }

    override suspend fun sealTarget(jobId: Long): String? =
        db.transaction<String?> { connection ->
            val target = connection.prepareStatement(JobSql.SELECT_SEAL_TARGET).use { statement ->
                statement.setLong(1, jobId)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getString(1) else null }
            }
            // An erased job must not look like one without a target: its audio would be sent out. An id never
            // handed out has no target.
            if (target == null && rowRemoved(connection, jobId)) throw JobGoneException("whisper-server: the job is gone")
            target
        }

    // True for an id that a row had and no row has: AUTOINCREMENT keeps the highest id it handed out.
    private fun rowRemoved(connection: Connection, jobId: Long): Boolean =
        readState(connection, jobId) == null && connection.prepareStatement(JobSql.SELECT_LAST_JOB_ID).use { statement ->
            statement.executeQuery().use { rows -> rows.next() && jobId <= rows.getLong(1) }
        }

    override suspend fun claimNext(): ClaimedJob? {
        val nowMs = clock.millis()
        return db.transaction<ClaimedJob?> { connection ->
            // The count and the claim share one write-locked transaction, so no number of loops
            // (or processes) can push the processing rows past maxProcessing (ADR-052). With the
            // default room of one, one processing row blocks every claim, as it always has.
            if (countWithStatus(connection, JobStatus.PROCESSING) >= maxProcessing) {
                null
            } else {
                // Never two jobs of one account at once: a busy account's queued jobs are skipped,
                // so each account's jobs still start in the order they were sent.
                val id = readOldestClaimableId(connection)
                if (id == null) null else startAttempt(connection, id, nowMs)
            }
        }
    }

    override suspend fun beginRetryAttempt(jobId: Long): Int =
        db.transaction<Int> { connection ->
            val state = readState(connection, jobId)
            if (state == null) throw JobGoneException("whisper-server: job $jobId is not processing")
            if (state.status != JobStatus.PROCESSING) {
                throw IllegalJobTransitionException("whisper-server: job $jobId is not processing")
            }
            if (state.attempts >= JobPolicy.MAX_ATTEMPTS) {
                throw IllegalJobTransitionException("whisper-server: job $jobId has no attempts left")
            }
            connection.prepareStatement(JobSql.NEXT_ATTEMPT).use { statement ->
                statement.setLong(1, jobId)
                statement.setString(2, JobStatus.PROCESSING.dbValue)
                statement.executeUpdate()
            }
            state.attempts + 1
        }

    override suspend fun complete(jobId: Long, result: String) {
        completeWithSealed(jobId, result, null)
    }

    override suspend fun completeWithSealed(jobId: Long, result: String, copy: SealedCopy?) {
        require(result.isNotBlank()) { "whisper-server: the result is blank" }
        val nowMs = clock.millis()
        db.transaction<Unit> { connection ->
            requireProcessing(connection, jobId)
            connection.prepareStatement(JobSql.FINISH_DONE).use { statement ->
                statement.setString(1, JobStatus.DONE.dbValue)
                statement.setString(2, result)
                statement.setLong(3, nowMs)
                statement.setLong(4, jobId)
                statement.setString(5, JobStatus.PROCESSING.dbValue)
                statement.executeUpdate()
            }
            deleteLanguage(connection, jobId)
            if (copy != null) {
                // The count and the insert share this one BEGIN IMMEDIATE transaction, so no
                // number of writers can pass the cap together (ADR-060): at the cap the job
                // still finishes above, the copy is refused and the refusal is counted.
                val held = connection.prepareStatement(JobSql.COUNT_OUTBOX).use { statement ->
                    statement.executeQuery().use { rows ->
                        check(rows.next()) { "whisper-server: the outbox count could not be read" }
                        rows.getInt(1)
                    }
                }
                if (held < SealedOutbox.MAX_OUTBOX_ROWS) {
                    connection.prepareStatement(JobSql.INSERT_OUTBOX).use { statement ->
                        statement.setString(1, copy.forwardId)
                        statement.setLong(2, copy.accountId)
                        statement.setString(3, copy.sealedB64)
                        statement.setLong(4, nowMs)
                        statement.executeUpdate()
                    }
                } else {
                    sealedCapRefusals.incrementAndGet()
                }
            }
        }
        // Outside the transaction: the pragma cannot run inside one, and only after the
        // commit is the audio gone from the log file too.
        db.checkpointTruncate()
    }

    /** The sealed copies the outbox row cap has refused since the last drain; reading resets the count. */
    override suspend fun takeSealedCapRefusals(): Long = sealedCapRefusals.getAndSet(0)

    override suspend fun fail(jobId: Long, error: String) {
        require(error.isNotBlank()) { "whisper-server: the error text is blank" }
        val nowMs = clock.millis()
        db.transaction<Unit> { connection ->
            requireProcessing(connection, jobId)
            connection.prepareStatement(JobSql.FINISH_FAILED).use { statement ->
                statement.setString(1, JobStatus.FAILED.dbValue)
                statement.setString(2, error)
                statement.setLong(3, nowMs)
                statement.setLong(4, jobId)
                statement.setString(5, JobStatus.PROCESSING.dbValue)
                statement.executeUpdate()
            }
            deleteLanguage(connection, jobId)
        }
        db.checkpointTruncate()
    }

    override suspend fun recoverInterrupted(): Int {
        val nowMs = clock.millis()
        val recovery = db.transaction<Recovery> { connection ->
            val failed = failExhausted(connection, nowMs)
            if (failed > 0) deleteLanguagesOfFinished(connection)
            val requeued = connection.prepareStatement(JobSql.REQUEUE_INTERRUPTED).use { statement ->
                statement.setString(1, JobStatus.QUEUED.dbValue)
                statement.setString(2, JobStatus.PROCESSING.dbValue)
                statement.executeUpdate()
            }
            Recovery(failed, requeued)
        }
        // Only a failed row dropped audio; a requeued row keeps its audio on purpose.
        if (recovery.failed > 0) db.checkpointTruncate()
        return recovery.failed + recovery.requeued
    }

    suspend fun fetch(jobId: Long, ownerAccountId: Long): JobPoll {
        val nowMs = clock.millis()
        // Read and (only once the window has passed) clear share one transaction: that is what makes
        // the lazy clear at the TTL boundary happen exactly once, however many callers race for it.
        // Inside the window nothing clears, so every caller reads the same result.
        val outcome = db.transaction<FetchOutcome> { connection ->
            fetchInTransaction(connection, jobId, ownerAccountId, nowMs)
        }
        if (outcome.cleared) db.checkpointTruncate()
        return outcome.poll
    }

    suspend fun purgeExpired(): Int {
        val nowMs = clock.millis()
        val cleared = db.transaction<Int> { connection ->
            connection.prepareStatement(JobSql.PURGE_EXPIRED).use { statement ->
                statement.setString(1, JobStatus.DONE.dbValue)
                statement.setLong(2, JobPolicy.expiryCutoffMs(nowMs))
                statement.executeUpdate()
            }
        }
        if (cleared > 0) db.checkpointTruncate()
        return cleared
    }

    // Erases the result text of every done job past the short fetch window (finished_at_ms + TTL <=
    // now), judged with the same cutoff fetch uses, so a lazy-clear and this purge never disagree.
    // The row stays; only its result is cleared. A fresh checkpointTruncate runs when anything went.
    suspend fun purgeTtl(): Int {
        val nowMs = clock.millis()
        val cleared = db.transaction<Int> { connection ->
            connection.prepareStatement(JobSql.PURGE_TTL).use { statement ->
                statement.setString(1, JobStatus.DONE.dbValue)
                statement.setLong(2, JobPolicy.resultWindowCutoffMs(nowMs, resultTtlMs))
                statement.executeUpdate()
            }
        }
        if (cleared > 0) db.checkpointTruncate()
        return cleared
    }

    // Deletes every finished row (done or failed) whose finish time is at least the result window
    // old, judged with the same cutoff fetch uses. Queued and processing rows are never touched.
    // AUTOINCREMENT keeps a deleted id from ever being handed out again; secure_delete zeroes the
    // freed pages and the checkpoint empties the log, so a deleted result leaves no copy behind once
    // that checkpoint finishes; a checkpoint that does not finish is retried on the next tick.
    suspend fun purgeFinished(): Int {
        val nowMs = clock.millis()
        val deleted = db.transaction<Int> { connection ->
            connection.prepareStatement(JobSql.DELETE_FINISHED).use { statement ->
                statement.setString(1, JobStatus.DONE.dbValue)
                statement.setString(2, JobStatus.FAILED.dbValue)
                statement.setLong(3, JobPolicy.resultWindowCutoffMs(nowMs, resultTtlMs))
                statement.executeUpdate()
            }
        }
        // A checkpoint left unfinished is retried here even when this tick deleted nothing.
        if (deleted > 0 || db.hasPendingCheckpoint()) db.checkpointTruncate()
        return deleted
    }

    suspend fun get(jobId: Long): Job? = db.transaction<Job?> { connection -> readJob(connection, jobId) }

    private fun fetchInTransaction(
        connection: Connection,
        jobId: Long,
        ownerAccountId: Long,
        nowMs: Long,
    ): FetchOutcome =
        connection.prepareStatement(JobSql.SELECT_FOR_FETCH).use { statement ->
            statement.setLong(1, jobId)
            statement.setLong(2, ownerAccountId)
            statement.executeQuery().use { rows ->
                if (rows.next()) answerFor(connection, jobId, rows, nowMs) else FetchOutcome(JobPoll.NotFound, false)
            }
        }

    private fun answerFor(connection: Connection, jobId: Long, rows: ResultSet, nowMs: Long): FetchOutcome {
        val status = JobStatus.fromDb(rows.getString(1))
        if (status == JobStatus.QUEUED) {
            val position = if (maxProcessing == 1) {
                val count = countQueuedBefore(connection, jobId)
                if (count > positionCap) null else 1 + count
            } else null
            return FetchOutcome(JobPoll.Pending(status, position), false)
        }
        if (status == JobStatus.PROCESSING) {
            return FetchOutcome(JobPoll.Pending(status), false)
        }
        if (status == JobStatus.FAILED) {
            val error: String? = rows.getString(2)
            val reason = checkNotNull(error) { "whisper-server: failed job without an error" }
            return FetchOutcome(JobPoll.Failed(reason), false)
        }
        val text: String? = rows.getString(3)
        if (text == null) return FetchOutcome(JobPoll.ResultGone, false)
        return takeResult(connection, jobId, text, rows.getLong(4), nowMs)
    }

    // Inside the fetch window the result is returned WITHOUT clearing, so every GET in the window
    // sees the same text (idempotent). Only once the window has passed is the row cleared here and
    // reported gone, even when no purge has run yet.
    private fun takeResult(
        connection: Connection,
        jobId: Long,
        text: String,
        finishedAtMs: Long,
        nowMs: Long,
    ): FetchOutcome {
        if (finishedAtMs > JobPolicy.resultWindowCutoffMs(nowMs, resultTtlMs)) {
            return FetchOutcome(JobPoll.Result(text), false)
        }
        connection.prepareStatement(JobSql.CLEAR_RESULT).use { statement ->
            statement.setLong(1, jobId)
            statement.executeUpdate()
        }
        return FetchOutcome(JobPoll.ResultGone, true)
    }

    private fun startAttempt(connection: Connection, id: Long, nowMs: Long): ClaimedJob {
        connection.prepareStatement(JobSql.START_ATTEMPT).use { statement ->
            statement.setString(1, JobStatus.PROCESSING.dbValue)
            statement.setLong(2, nowMs)
            statement.setLong(3, id)
            statement.setString(4, JobStatus.QUEUED.dbValue)
            check(statement.executeUpdate() == 1) { "whisper-server: the queued job could not be claimed" }
        }
        val job = checkNotNull(readJob(connection, id)) { "whisper-server: the claimed job could not be read back" }
        return ClaimedJob(job, readAudio(connection, id), readLanguage(connection, id))
    }

    private fun readLanguage(connection: Connection, jobId: Long): String? =
        connection.prepareStatement(JobSql.SELECT_LANGUAGE).use { statement ->
            statement.setLong(1, jobId)
            statement.executeQuery().use { rows -> if (rows.next()) rows.getString(1) else null }
        }

    // A finished job no longer needs its language: it was only kept for the forward.
    private fun deleteLanguage(connection: Connection, jobId: Long) {
        connection.prepareStatement(JobSql.DELETE_LANGUAGE).use { statement ->
            statement.setLong(1, jobId)
            statement.executeUpdate()
        }
    }

    private fun deleteLanguagesOfFinished(connection: Connection) {
        connection.prepareStatement(JobSql.DELETE_LANGUAGES_OF_FINISHED).use { statement ->
            statement.setString(1, JobStatus.DONE.dbValue)
            statement.setString(2, JobStatus.FAILED.dbValue)
            statement.executeUpdate()
        }
    }

    private fun failExhausted(connection: Connection, nowMs: Long): Int =
        connection.prepareStatement(JobSql.FAIL_EXHAUSTED).use { statement ->
            statement.setString(1, JobStatus.FAILED.dbValue)
            statement.setString(2, INTERRUPTED_ERROR)
            statement.setLong(3, nowMs)
            statement.setString(4, JobStatus.PROCESSING.dbValue)
            statement.setInt(5, JobPolicy.MAX_ATTEMPTS)
            statement.executeUpdate()
        }

    private fun requireProcessing(connection: Connection, jobId: Long) {
        val state = readState(connection, jobId)
        if (state == null) {
            throw JobGoneException("whisper-server: job $jobId does not exist")
        }
        if (state.status != JobStatus.PROCESSING) {
            throw IllegalJobTransitionException(
                "whisper-server: job $jobId is not processing (status ${state.status.dbValue})",
            )
        }
    }

    private fun countWithStatus(connection: Connection, status: JobStatus): Int =
        connection.prepareStatement(JobSql.COUNT_WITH_STATUS).use { statement ->
            statement.setString(1, status.dbValue)
            statement.executeQuery().use { rows ->
                check(rows.next()) { "whisper-server: the count of jobs could not be read" }
                rows.getInt(1)
            }
        }

    private fun countWithStatusForAccount(connection: Connection, status: JobStatus, ownerAccountId: Long): Int =
        connection.prepareStatement(JobSql.COUNT_WITH_STATUS_FOR_ACCOUNT).use { statement ->
            statement.setString(1, status.dbValue)
            statement.setLong(2, ownerAccountId)
            statement.executeQuery().use { rows ->
                check(rows.next()) { "whisper-server: the count of jobs could not be read" }
                rows.getInt(1)
            }
        }

    private fun readOldestClaimableId(connection: Connection): Long? =
        connection.prepareStatement(JobSql.SELECT_OLDEST_CLAIMABLE_ID).use { statement ->
            statement.setString(1, JobStatus.QUEUED.dbValue)
            statement.setString(2, JobStatus.PROCESSING.dbValue)
            statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else null }
        }

    private fun countQueuedBefore(connection: Connection, jobId: Long): Int =
        connection.prepareStatement(JobSql.COUNT_QUEUED_BEFORE).use { statement ->
            statement.setString(1, JobStatus.QUEUED.dbValue)
            statement.setLong(2, jobId)
            statement.setInt(3, positionCap + 1)
            statement.executeQuery().use { rows ->
                check(rows.next()) { "whisper-server: the queue position could not be read" }
                rows.getInt(1)
            }
        }

    private fun readState(connection: Connection, jobId: Long): State? =
        connection.prepareStatement(JobSql.SELECT_STATE).use { statement ->
            statement.setLong(1, jobId)
            statement.executeQuery().use { rows ->
                if (rows.next()) State(JobStatus.fromDb(rows.getString(1)), rows.getInt(2)) else null
            }
        }

    private fun readJob(connection: Connection, jobId: Long): Job? =
        connection.prepareStatement(JobSql.SELECT_META).use { statement ->
            statement.setLong(1, jobId)
            statement.executeQuery().use { rows -> if (rows.next()) toJob(rows) else null }
        }

    private fun readAudio(connection: Connection, jobId: Long): ByteArray =
        connection.prepareStatement(JobSql.SELECT_AUDIO).use { statement ->
            statement.setLong(1, jobId)
            statement.executeQuery().use { rows ->
                check(rows.next()) { "whisper-server: the claimed job has no row" }
                val audio: ByteArray? = rows.getBytes(1)
                checkNotNull(audio) { "whisper-server: the claimed job has no audio" }
            }
        }

    private fun readLastInsertId(connection: Connection): Long =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT last_insert_rowid()").use { rows ->
                check(rows.next()) { "whisper-server: the new job row could not be read back" }
                rows.getLong(1)
            }
        }

    private fun toJob(rows: ResultSet): Job {
        val error: String? = rows.getString(5)
        return Job(
            id = rows.getLong(1),
            ownerAccountId = rows.getLong(2),
            status = JobStatus.fromDb(rows.getString(3)),
            attempts = rows.getInt(4),
            error = error,
            createdAt = Instant.ofEpochMilli(rows.getLong(6)),
            startedAt = optionalInstant(rows, 7),
            finishedAt = optionalInstant(rows, 8),
        )
    }

    // getLong answers 0 for NULL, so wasNull must be asked right after it.
    private fun optionalInstant(rows: ResultSet, column: Int): Instant? {
        val millis = rows.getLong(column)
        return if (rows.wasNull()) null else Instant.ofEpochMilli(millis)
    }

    companion object {
        /** The most jobs that may be processing at once (BREAKER_WHISPER_WORKERS, ADR-052). */
        const val MAX_PROCESSING_LIMIT: Int = 16

        /** The cap for queue_position: more than this many ahead means no position (ADR-052). */
        const val POSITION_CAP: Int = 1000

        /** The queue caps' default: no cap. */
        const val NO_QUEUE_CAP: Int = Int.MAX_VALUE

        private const val INTERRUPTED_ERROR = "the service call was interrupted by a restart and no retries are left"
    }
}

/** Which queue cap refused an enqueue: the server's total or one account's. */
internal enum class QueueCap { TOTAL, PER_ACCOUNT }

/** An enqueue refused by the queue cap [cap]. Nothing is written. */
internal class QueueFullException(val cap: QueueCap, message: String) : RuntimeException(message)
