package dev.breaker.server.whisper.jobs

// Every statement names its columns. Only the audio query selects the audio column,
// so a poll or a metadata read never drags a large value off its overflow pages.
// Status values are bound, never spelled in the SQL, so they cannot drift from JobStatus.
internal object JobSql {
    private const val META_COLUMNS =
        "id, owner_account_id, status, attempts, error, created_at_ms, started_at_ms, finished_at_ms"

    const val INSERT =
        "INSERT INTO jobs (owner_account_id, status, attempts, created_at_ms, audio) VALUES (?, ?, 0, ?, ?)"

    const val INSERT_LANGUAGE = "INSERT INTO job_languages (job_id, language) VALUES (?, ?)"

    const val SELECT_LANGUAGE = "SELECT language FROM job_languages WHERE job_id = ?"

    const val DELETE_LANGUAGE = "DELETE FROM job_languages WHERE job_id = ?"

    // After a recovery failed the exhausted jobs: their languages are no longer needed.
    const val DELETE_LANGUAGES_OF_FINISHED =
        "DELETE FROM job_languages WHERE job_id IN (SELECT id FROM jobs WHERE status IN (?, ?))"

    const val COUNT_WITH_STATUS = "SELECT count(*) FROM jobs WHERE status = ?"

    // The queued jobs of one account, for the per-account queue cap. Bound: status, owner.
    const val COUNT_WITH_STATUS_FOR_ACCOUNT = "SELECT count(*) FROM jobs WHERE status = ? AND owner_account_id = ?"

    // The oldest queued job whose account has no job processing (ADR-052). Bound: queued, processing.
    // With nothing processing this is simply the oldest queued job.
    const val SELECT_OLDEST_CLAIMABLE_ID =
        "SELECT q.id FROM jobs q WHERE q.status = ? AND NOT EXISTS " +
            "(SELECT 1 FROM jobs p WHERE p.status = ? AND p.owner_account_id = q.owner_account_id) " +
            "ORDER BY q.id LIMIT 1"

    // How many queued jobs (of every account) were created before the given one. Bound: queued, id, limit.
    // The LIMIT is positionCap + 1; the caller returns null when the count exceeds positionCap.
    const val COUNT_QUEUED_BEFORE = "SELECT count(*) FROM (SELECT 1 FROM jobs WHERE status = ? AND id < ? LIMIT ?)"

    const val SELECT_META = "SELECT $META_COLUMNS FROM jobs WHERE id = ?"

    const val SELECT_AUDIO = "SELECT audio FROM jobs WHERE id = ?"

    const val SELECT_STATE = "SELECT status, attempts FROM jobs WHERE id = ?"

    const val SELECT_FOR_FETCH =
        "SELECT status, error, result, finished_at_ms FROM jobs WHERE id = ? AND owner_account_id = ?"

    const val START_ATTEMPT =
        "UPDATE jobs SET status = ?, attempts = attempts + 1, started_at_ms = ? WHERE id = ? AND status = ?"

    const val NEXT_ATTEMPT = "UPDATE jobs SET attempts = attempts + 1 WHERE id = ? AND status = ?"

    const val FINISH_DONE =
        "UPDATE jobs SET status = ?, result = ?, finished_at_ms = ?, audio = NULL WHERE id = ? AND status = ?"

    const val FINISH_FAILED =
        "UPDATE jobs SET status = ?, error = ?, finished_at_ms = ?, audio = NULL WHERE id = ? AND status = ?"

    // Must run before REQUEUE_INTERRUPTED: what is left in processing afterwards has
    // attempts left, which is what REQUEUE_INTERRUPTED relies on.
    const val FAIL_EXHAUSTED =
        "UPDATE jobs SET status = ?, error = ?, finished_at_ms = ?, audio = NULL " +
            "WHERE status = ? AND attempts >= ?"

    const val REQUEUE_INTERRUPTED = "UPDATE jobs SET status = ?, started_at_ms = NULL WHERE status = ?"

    const val CLEAR_RESULT = "UPDATE jobs SET result = NULL WHERE id = ?"

    const val PURGE_EXPIRED =
        "UPDATE jobs SET result = NULL WHERE status = ? AND result IS NOT NULL AND finished_at_ms <= ?"

    // Mirrors PURGE_EXPIRED but on the short fetch window: the bound cutoff is finished_at_ms + the
    // result TTL (JobPolicy.resultWindowCutoffMs), not the 24h one above, so the purge-to-404 runs on
    // the 10-minute window while PURGE_EXPIRED keeps its 24h schedule untouched.
    const val PURGE_TTL =
        "UPDATE jobs SET result = NULL WHERE status = ? AND result IS NOT NULL AND finished_at_ms <= ?"

    // The finished-row purge: a done or failed row past the result window is deleted whole.
    const val DELETE_FINISHED = "DELETE FROM jobs WHERE status IN (?, ?) AND finished_at_ms <= ?"

    // The seal target of a job: the box public key kept at enqueue, removed with its job.
    const val INSERT_SEAL_TARGET = "INSERT INTO job_seal_targets (job_id, box_pubkey) VALUES (?, ?)"

    const val SELECT_SEAL_TARGET = "SELECT box_pubkey FROM job_seal_targets WHERE job_id = ?"

    // The highest job id ever handed out.
    const val SELECT_LAST_JOB_ID = "SELECT seq FROM sqlite_sequence WHERE name = 'jobs'"

    // The sealed outbox: sealed text only, and no foreign key to jobs, so a copy survives the purge.
    const val INSERT_OUTBOX =
        "INSERT INTO sealed_outbox (forward_id, account_id, sealed_b64, created_at_ms, attempts) " +
            "VALUES (?, ?, ?, ?, 0)"

    const val SELECT_OUTBOX_OLDEST =
        "SELECT forward_id, account_id, sealed_b64, created_at_ms, attempts FROM sealed_outbox " +
            "ORDER BY created_at_ms, forward_id LIMIT ?"

    // The exclusion read: one ? per excluded account, then the LIMIT. Only question marks are
    // ever spliced into this string, and the count is bounded by the caller's require(), so the
    // statement can never grow past the driver's parameter ceiling.
    fun outboxOldestExcluding(excludedCount: Int): String =
        "SELECT forward_id, account_id, sealed_b64, created_at_ms, attempts FROM sealed_outbox " +
            "WHERE account_id NOT IN (" + List(excludedCount) { "?" }.joinToString(", ") + ") " +
            "ORDER BY created_at_ms, forward_id LIMIT ?"

    const val DELETE_OUTBOX = "DELETE FROM sealed_outbox WHERE forward_id = ?"

    const val NEXT_OUTBOX_ATTEMPT = "UPDATE sealed_outbox SET attempts = attempts + 1 WHERE forward_id = ?"

    const val SELECT_OUTBOX_ATTEMPTS = "SELECT attempts FROM sealed_outbox WHERE forward_id = ?"

    const val DELETE_OUTBOX_OLDER = "DELETE FROM sealed_outbox WHERE created_at_ms <= ?"

    const val COUNT_OUTBOX = "SELECT count(*) FROM sealed_outbox"

    // The erase of one account.
    const val DELETE_ACCOUNT_JOBS = "DELETE FROM jobs WHERE owner_account_id = ?"

    const val DELETE_ACCOUNT_OUTBOX = "DELETE FROM sealed_outbox WHERE account_id = ?"
}
