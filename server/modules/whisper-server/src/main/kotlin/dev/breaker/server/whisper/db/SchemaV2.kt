package dev.breaker.server.whisper.db

internal object SchemaV2 {
    // One optional language per job: the language the caller asked for, forwarded to the
    // transcription service. It is a table of its own, not a column of `jobs`, so the jobs columns
    // keep their storage order with the large audio last (see SchemaV1). A row exists only while
    // its job is queued or processing: the store removes it when the job finishes, and the foreign
    // key removes it with its job. The value is the primary language subtag, 2 or 3 lower-case
    // ASCII letters (the route has already normalised it).
    private val createJobLanguages: String = """
        CREATE TABLE job_languages (
          job_id    INTEGER PRIMARY KEY REFERENCES jobs (id) ON DELETE CASCADE,
          language  TEXT    NOT NULL CHECK (length(language) BETWEEN 2 AND 3 AND language NOT GLOB '*[^a-z]*')
        )
    """.trimIndent()

    val MIGRATION: Migration = Migration(2, listOf(createJobLanguages))
}
