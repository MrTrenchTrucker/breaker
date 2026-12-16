package dev.breaker.server.syncapi.db

/** Migration 12: creates the transcription_service table for the configured transcription service. */
internal object SchemaV12 {
    private val createTranscriptionService: String =
        "CREATE TABLE transcription_service (" +
            "  id            INTEGER NOT NULL PRIMARY KEY CHECK (id = 1), " +
            "  name          TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 64), " +
            "  base_url      TEXT NOT NULL CHECK (length(base_url) BETWEEN 1 AND 2048), " +
            "  api_key       TEXT CHECK (api_key IS NULL OR length(api_key) BETWEEN 1 AND 512), " +
            "  enabled       INTEGER NOT NULL CHECK (enabled IN (0, 1)))"

    val MIGRATION: Migration = Migration(
        12,
        listOf(createTranscriptionService),
    )
}
