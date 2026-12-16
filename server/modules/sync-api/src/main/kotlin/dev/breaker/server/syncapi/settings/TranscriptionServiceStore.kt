package dev.breaker.server.syncapi.settings

import dev.breaker.server.syncapi.db.SqliteDatabase
import java.sql.Types

/** Reads and writes the configured transcription service from the single-row transcription_service table. */
internal class TranscriptionServiceStore(private val db: SqliteDatabase) {

    /** The stored row, or null when the table holds no row. */
    suspend fun read(): StoredTranscriptionService? {
        return db.transaction<StoredTranscriptionService?> { connection ->
            connection.prepareStatement(
                "SELECT name, base_url, enabled, api_key FROM transcription_service WHERE id = 1",
            ).use { statement ->
                statement.executeQuery().use { rows ->
                    if (rows.next()) {
                        StoredTranscriptionService(
                            name = rows.getString(1),
                            baseUrl = rows.getString(2),
                            enabled = rows.getLong(3) != 0L,
                            apiKey = rows.getString(4),
                        )
                    } else {
                        null
                    }
                }
            }
        }
    }

    /** Writes the single row; a null [apiKey] keeps the stored key, and the row is created by the first write. */
    suspend fun write(name: String, baseUrl: String, enabled: Boolean, apiKey: String? = null) {
        db.transaction<Unit> { connection ->
            val enabledValue = if (enabled) 1 else 0
            connection.prepareStatement(
                "INSERT INTO transcription_service (id, name, base_url, api_key, enabled) VALUES (1, ?, ?, ?, ?) " +
                    "ON CONFLICT(id) DO UPDATE SET " +
                    "name = excluded.name, " +
                    "base_url = excluded.base_url, " +
                    "enabled = excluded.enabled, " +
                    "api_key = COALESCE(excluded.api_key, transcription_service.api_key)",
            ).use { statement ->
                statement.setString(1, name)
                statement.setString(2, baseUrl)
                if (apiKey == null) statement.setNull(3, Types.VARCHAR) else statement.setString(3, apiKey)
                statement.setInt(4, enabledValue)
                statement.executeUpdate()
            }
        }
    }
}

/** One stored row: the configured service and its optional API key. [toString] redacts the key. */
internal data class StoredTranscriptionService(
    val name: String,
    val baseUrl: String,
    val enabled: Boolean,
    val apiKey: String?,
) {

    override fun toString(): String =
        "StoredTranscriptionService(name=$name, baseUrl=$baseUrl, enabled=$enabled, " +
        "apiKey=${if (apiKey == null) "null" else "<redacted>"})"
}
