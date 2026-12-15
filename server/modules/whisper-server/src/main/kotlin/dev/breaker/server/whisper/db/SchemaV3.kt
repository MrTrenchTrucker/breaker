package dev.breaker.server.whisper.db

// Schema 3 adds two tables.
//
// job_seal_targets keeps, for one job, the owner's box public key that was sent when the job was
// queued. It is a table of its own, like job_languages, and the foreign key removes it with its job.
//
// sealed_outbox keeps one row per sealed copy of a result that still waits for delivery. It holds
// sealed text only, as base64, never the plaintext result. It has no foreign key to jobs on purpose:
// a finished job row is deleted once its result window has passed, and an undelivered copy must
// survive that deletion.
internal object SchemaV3 {
    // A box public key is 32 bytes, which is 44 base64 characters.
    private val createJobSealTargets: String = """
        CREATE TABLE job_seal_targets (
          job_id      INTEGER PRIMARY KEY REFERENCES jobs (id) ON DELETE CASCADE,
          box_pubkey  TEXT    NOT NULL CHECK (length(box_pubkey) = 44)
        )
    """.trimIndent()

    // A forward id is a canonical UUID of 36 characters. The sealed text length bounds are the base64
    // lengths of the smallest and largest sealed box the intake accepts: 68 characters (49 bytes,
    // padded) and 1048492 characters (786368 bytes, padded). Both are multiples of 4.
    private val createSealedOutbox: String = """
        CREATE TABLE sealed_outbox (
          forward_id     TEXT    PRIMARY KEY CHECK (length(forward_id) = 36),
          account_id     INTEGER NOT NULL CHECK (account_id > 0),
          sealed_b64     TEXT    NOT NULL CHECK (length(sealed_b64) BETWEEN 68 AND 1048492 AND length(sealed_b64) % 4 = 0),
          created_at_ms  INTEGER NOT NULL,
          attempts       INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0)
        )
    """.trimIndent()

    private val createOutboxIndex: String =
        "CREATE INDEX sealed_outbox_created ON sealed_outbox (created_at_ms, forward_id)"

    val MIGRATION: Migration = Migration(3, listOf(createJobSealTargets, createSealedOutbox, createOutboxIndex))
}
