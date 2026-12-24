package dev.breaker.server.training.store

import dev.breaker.server.training.db.TrainingDatabase
import dev.breaker.server.training.worker.WorkerStore
import dev.breaker.shared.api.SampleReceipt
import dev.breaker.shared.api.TrainingJobFailure
import dev.breaker.shared.api.TrainingJobState
import dev.breaker.shared.api.TrainingJobStatus
import dev.breaker.shared.api.TrainingKind
import dev.breaker.shared.api.training.TrainingContract
import java.security.SecureRandom
import java.sql.Connection

/** What [TrainingStore.putSample] answered. */
internal sealed interface PutSample {
    /** Stored now, or stored before under the same id (the same receipt). */
    data class Stored(val receipt: SampleReceipt) : PutSample

    /** The kind already holds [TrainingContract.MAX_SAMPLES_PER_KIND] other samples. */
    data object Full : PutSample
}

/** What [TrainingStore.startJob] answered. */
internal sealed interface StartJob {
    val status: TrainingJobStatus

    /** A new queued job. */
    data class Created(override val status: TrainingJobStatus) : StartJob

    /** The account's job that was already queued or running. */
    data class Existing(override val status: TrainingJobStatus) : StartJob
}

/** A job the worker has moved to running. */
internal data class ClaimedJob(val jobId: String, val accountId: Long, val generation: Long)

/** One stored sample, as handed to the trainer. */
internal data class StoredSample(val kind: TrainingKind, val sampleId: String, val bytes: ByteArray)

/** What [TrainingStore.model] answered. */
internal sealed interface ModelLookup {
    /** No such job of this account, or its model was deleted or replaced. */
    data object NotFound : ModelLookup

    /** The job is queued, running or failed. */
    data object NotDone : ModelLookup

    data class Found(val bytes: ByteArray, val sha256: String, val sizeBytes: Int, val samplesUsed: Int) : ModelLookup
}

/**
 * The training data of every account: samples, jobs and the current model, in one SQLite file.
 *
 * Every method takes the account id the token check resolved and reads or writes only that
 * account's rows (N13): there is no method that reaches another account's data by job id or
 * sample id alone. The worker's methods ([claimNext], [samplesFor], [finishDone], [finishFailed])
 * carry the account id of the claimed job.
 */
internal class TrainingStore(
    internal val db: TrainingDatabase,
    private val newJobId: () -> String = ::randomJobId,
) : WorkerStore {

    /** Accounts gone for good; read and written inside transactions only. Memory is enough: ids are not reused. */
    internal val goneAccounts = HashSet<Long>()

    suspend fun putSample(accountId: Long, kind: TrainingKind, sampleId: String, bytes: ByteArray): PutSample {
        require(bytes.isNotEmpty()) { "training: the sample is empty" }
        require(bytes.size <= TrainingContract.MAX_SAMPLE_BYTES) { "training: the sample is too large" }
        val kindText = kind.wire()
        return db.transaction { c ->
            refuseGone(accountId)
            ensureAccount(c, accountId)
            val existing = c.prepareStatement(
                "SELECT size_bytes FROM samples WHERE account_id = ? AND kind = ? AND sample_id = ?",
            ).use { s ->
                s.setLong(1, accountId)
                s.setString(2, kindText)
                s.setString(3, sampleId)
                s.executeQuery().use { r -> if (r.next()) r.getInt(1) else null }
            }
            val count = countSamples(c, accountId, kindText)
            when {
                existing != null -> PutSample.Stored(SampleReceipt(sampleId, kind, existing, count))
                count >= TrainingContract.MAX_SAMPLES_PER_KIND -> PutSample.Full
                else -> {
                    c.prepareStatement(
                        "INSERT INTO samples (account_id, kind, sample_id, size_bytes, bytes) VALUES (?, ?, ?, ?, ?)",
                    ).use { s ->
                        s.setLong(1, accountId)
                        s.setString(2, kindText)
                        s.setString(3, sampleId)
                        s.setInt(4, bytes.size)
                        s.setBytes(5, bytes)
                        s.executeUpdate()
                    }
                    PutSample.Stored(SampleReceipt(sampleId, kind, bytes.size, count + 1))
                }
            }
        }
    }

    /**
     * Deletes every sample of the account and moves its generation on. A queued job of the
     * account ends failed with too_few_samples now; a running one ends that way when the worker
     * tries to finish it ([finishDone] sees the generation moved), so no job reports done with a
     * model built from deleted samples.
     */
    suspend fun deleteSamples(accountId: Long) {
        db.transaction { c ->
            refuseGone(accountId)
            ensureAccount(c, accountId)
            c.prepareStatement("DELETE FROM samples WHERE account_id = ?").use { s ->
                s.setLong(1, accountId)
                s.executeUpdate()
            }
            c.prepareStatement("UPDATE accounts SET generation = generation + 1 WHERE account_id = ?").use { s ->
                s.setLong(1, accountId)
                s.executeUpdate()
            }
            c.prepareStatement(
                "UPDATE jobs SET state = 'failed', failure = 'too_few_samples' WHERE account_id = ? AND state = 'queued'",
            ).use { s ->
                s.setLong(1, accountId)
                s.executeUpdate()
            }
        }
    }

    suspend fun startJob(accountId: Long): StartJob = db.transaction { c ->
        refuseGone(accountId)
        val active = c.prepareStatement(
            "SELECT job_id, state FROM jobs WHERE account_id = ? AND state IN ('queued', 'running') ORDER BY seq LIMIT 1",
        ).use { s ->
            s.setLong(1, accountId)
            s.executeQuery().use { r -> if (r.next()) r.getString(1) to r.getString(2) else null }
        }
        if (active != null) {
            StartJob.Existing(TrainingJobStatus(active.first, stateOf(active.second)))
        } else {
            val generation = ensureAccount(c, accountId)
            val jobId = newJobId()
            c.prepareStatement(
                "INSERT INTO jobs (job_id, account_id, state, failure, generation) VALUES (?, ?, 'queued', NULL, ?)",
            ).use { s ->
                s.setString(1, jobId)
                s.setLong(2, accountId)
                s.setLong(3, generation)
                s.executeUpdate()
            }
            StartJob.Created(TrainingJobStatus(jobId, TrainingJobState.QUEUED))
        }
    }

    /** The job of this account, or null for an unknown job and for another account's job alike. */
    suspend fun jobStatus(accountId: Long, jobId: String): TrainingJobStatus? = db.transaction { c ->
        c.prepareStatement("SELECT state, failure FROM jobs WHERE account_id = ? AND job_id = ?").use { s ->
            s.setLong(1, accountId)
            s.setString(2, jobId)
            s.executeQuery().use { r ->
                if (!r.next()) null else TrainingJobStatus(jobId, stateOf(r.getString(1)), r.getString(2)?.let(::failureOf))
            }
        }
    }

    /** Moves the oldest queued job to running. Null when a job is already running or none is queued. */
    override suspend fun claimNext(): ClaimedJob? = db.transaction { c ->
        val running = c.prepareStatement("SELECT 1 FROM jobs WHERE state = 'running' LIMIT 1").use { s ->
            s.executeQuery().use { r -> r.next() }
        }
        if (running) return@transaction null
        val next = c.prepareStatement(
            "SELECT seq, job_id, account_id, generation FROM jobs WHERE state = 'queued' ORDER BY seq LIMIT 1",
        ).use { s ->
            s.executeQuery().use { r ->
                if (r.next()) Pair(r.getLong(1), ClaimedJob(r.getString(2), r.getLong(3), r.getLong(4))) else null
            }
        } ?: return@transaction null
        c.prepareStatement("UPDATE jobs SET state = 'running' WHERE seq = ? AND state = 'queued'").use { s ->
            s.setLong(1, next.first)
            s.executeUpdate()
        }
        next.second
    }

    /** The account's samples, or null when its samples were deleted since [generation]. */
    override suspend fun samplesFor(accountId: Long, generation: Long): List<StoredSample>? = db.transaction { c ->
        if (currentGeneration(c, accountId) != generation) return@transaction null
        c.prepareStatement(
            "SELECT kind, sample_id, bytes FROM samples WHERE account_id = ? ORDER BY kind, sample_id",
        ).use { s ->
            s.setLong(1, accountId)
            s.executeQuery().use { r ->
                val out = ArrayList<StoredSample>()
                while (r.next()) {
                    out.add(StoredSample(kindOf(r.getString(1)), r.getString(2), r.getBytes(3)))
                }
                out
            }
        }
    }

    /**
     * Finishes a running job as done and makes [archive] the account's model, in one transaction.
     * When the account's samples were deleted since the job started, the job ends failed with
     * too_few_samples instead, nothing is stored, and the answer is false.
     */
    override suspend fun finishDone(job: ClaimedJob, archive: ByteArray, sha256: String, samplesUsed: Int): Boolean {
        require(archive.isNotEmpty() && archive.size <= TrainingContract.MAX_MODEL_BYTES) { "training: bad model size" }
        require(samplesUsed >= 1) { "training: a model needs at least one sample" }
        return db.transaction { c ->
            if (!requireRunning(c, job)) return@transaction false
            if (currentGeneration(c, job.accountId) != job.generation) {
                setFailed(c, job, TrainingJobFailure.TOO_FEW_SAMPLES)
                return@transaction false
            }
            c.prepareStatement("UPDATE jobs SET state = 'done' WHERE job_id = ? AND account_id = ? AND state = 'running'").use { s ->
                s.setString(1, job.jobId)
                s.setLong(2, job.accountId)
                s.executeUpdate()
            }
            deleteModelRow(c, job.accountId)
            c.prepareStatement(
                "INSERT INTO models (account_id, job_id, sha256, size_bytes, samples_used, bytes) VALUES (?, ?, ?, ?, ?, ?)",
            ).use { s ->
                s.setLong(1, job.accountId)
                s.setString(2, job.jobId)
                s.setString(3, sha256)
                s.setInt(4, archive.size)
                s.setInt(5, samplesUsed)
                s.setBytes(6, archive)
                s.executeUpdate()
            }
            true
        }
    }

    override suspend fun finishFailed(job: ClaimedJob, failure: TrainingJobFailure) {
        db.transaction { c ->
            if (requireRunning(c, job)) setFailed(c, job, failure)
        }
    }

    /** A job left running by a stopped process ends failed with training_error. Answers how many. */
    suspend fun recoverInterrupted(): Int = db.transaction { c ->
        c.prepareStatement("UPDATE jobs SET state = 'failed', failure = 'training_error' WHERE state = 'running'").use { s ->
            s.executeUpdate()
        }
    }

    suspend fun model(accountId: Long, jobId: String): ModelLookup = db.transaction { c ->
        val state = c.prepareStatement("SELECT state FROM jobs WHERE account_id = ? AND job_id = ?").use { s ->
            s.setLong(1, accountId)
            s.setString(2, jobId)
            s.executeQuery().use { r -> if (r.next()) r.getString(1) else null }
        } ?: return@transaction ModelLookup.NotFound
        if (stateOf(state) != TrainingJobState.DONE) return@transaction ModelLookup.NotDone
        c.prepareStatement(
            "SELECT bytes, sha256, size_bytes, samples_used FROM models WHERE account_id = ? AND job_id = ?",
        ).use { s ->
            s.setLong(1, accountId)
            s.setString(2, jobId)
            s.executeQuery().use { r ->
                if (!r.next()) ModelLookup.NotFound else ModelLookup.Found(r.getBytes(1), r.getString(2), r.getInt(3), r.getInt(4))
            }
        }
    }

    suspend fun deleteModel(accountId: Long) {
        db.transaction { c -> deleteModelRow(c, accountId) }
    }

    private fun deleteModelRow(c: Connection, accountId: Long) {
        c.prepareStatement("DELETE FROM models WHERE account_id = ?").use { s ->
            s.setLong(1, accountId)
            s.executeUpdate()
        }
    }

    /** False when the row is gone (its account is erased); a row in another state is a fault. */
    private fun requireRunning(c: Connection, job: ClaimedJob): Boolean {
        val state = c.prepareStatement("SELECT state FROM jobs WHERE job_id = ? AND account_id = ?").use { s ->
            s.setString(1, job.jobId)
            s.setLong(2, job.accountId)
            s.executeQuery().use { r -> if (r.next()) r.getString(1) else null }
        }
        if (state == null) return false
        check(state == "running") { "training: the job is not running" }
        return true
    }

    private fun setFailed(c: Connection, job: ClaimedJob, failure: TrainingJobFailure) {
        c.prepareStatement(
            "UPDATE jobs SET state = 'failed', failure = ? WHERE job_id = ? AND account_id = ? AND state = 'running'",
        ).use { s ->
            s.setString(1, failure.wire())
            s.setString(2, job.jobId)
            s.setLong(3, job.accountId)
            s.executeUpdate()
        }
    }

    /** Makes sure the account row exists and answers its generation. */
    private fun ensureAccount(c: Connection, accountId: Long): Long {
        currentGeneration(c, accountId)?.let { return it }
        c.prepareStatement("INSERT INTO accounts (account_id, generation) VALUES (?, 0)").use { s ->
            s.setLong(1, accountId)
            s.executeUpdate()
        }
        return 0
    }

    private fun currentGeneration(c: Connection, accountId: Long): Long? =
        c.prepareStatement("SELECT generation FROM accounts WHERE account_id = ?").use { s ->
            s.setLong(1, accountId)
            s.executeQuery().use { r -> if (r.next()) r.getLong(1) else null }
        }

    private fun countSamples(c: Connection, accountId: Long, kind: String): Int =
        c.prepareStatement("SELECT COUNT(1) FROM samples WHERE account_id = ? AND kind = ?").use { s ->
            s.setLong(1, accountId)
            s.setString(2, kind)
            s.executeQuery().use { r -> if (r.next()) r.getInt(1) else 0 }
        }
}

/** The lower-case wire text of a kind, as the contract and the table use it. */
internal fun TrainingKind.wire(): String = name.lowercase()

internal fun TrainingJobState.wire(): String = name.lowercase()

internal fun TrainingJobFailure.wire(): String = name.lowercase()

private fun stateOf(text: String): TrainingJobState =
    checkNotNull(TrainingJobState.fromString(text)) { "training: unknown job state in the database" }

private fun failureOf(text: String): TrainingJobFailure =
    checkNotNull(TrainingJobFailure.fromString(text)) { "training: unknown job failure in the database" }

private fun kindOf(text: String): TrainingKind =
    checkNotNull(TrainingKind.fromString(text)) { "training: unknown sample kind in the database" }

private val RANDOM = SecureRandom()

/** "job-" and 16 random hex digits: inside the contract's 1..64 letters, digits, '-' and '_'. */
internal fun randomJobId(): String {
    val bytes = ByteArray(8)
    RANDOM.nextBytes(bytes)
    return "job-" + bytes.joinToString("") { "%02x".format(it) }
}
