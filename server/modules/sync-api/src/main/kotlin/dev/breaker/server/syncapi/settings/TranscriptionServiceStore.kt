package dev.breaker.server.syncapi.settings

import dev.breaker.server.syncapi.db.SqliteDatabase
import java.sql.Connection
import java.sql.Types

/**
 * Reads and writes the configured transcription service from the single-row transcription_service table.
 *
 * Beside the row stands a mark in server_settings: the number [serviceMark] gives for the saved address and key.
 * A row counts only while both give that number. Releases that do not know the mark write the row alone and
 * keep the key whatever the address is, so their row can hold the key of one server with the address of another.
 * A key such a release has changed for the same server does not count either, until it is saved here.
 */
internal class TranscriptionServiceStore(private val db: SqliteDatabase) {
    private companion object {
        const val IN_USE_KEY = "transcription_service_in_use"
    }

    /**
     * The stored row, or null when the table holds no row. A row without its mark has inUse false and a null
     * apiKey: the key does not leave the store.
     */
    suspend fun read(): StoredTranscriptionService? {
        return db.transaction<StoredTranscriptionService?> { connection -> readRow(connection) }
    }

    /**
     * Writes the single row and its mark in one transaction; the row is created by the first write. A null
     * [apiKey] keeps the stored key only when the stored row is in use and names the same server as [baseUrl]
     * ([sameServiceOrigin]); otherwise the stored key is dropped, so one server never gets the key of another.
     */
    suspend fun write(name: String, baseUrl: String, enabled: Boolean, apiKey: String? = null) {
        db.transaction<Unit> { connection ->
            val key = apiKey ?: readRow(connection)?.takeIf { sameServiceOrigin(it.baseUrl, baseUrl) }?.apiKey
            val enabledValue = if (enabled) 1 else 0
            connection.prepareStatement(
                "INSERT INTO transcription_service (id, name, base_url, api_key, enabled) VALUES (1, ?, ?, ?, ?) " +
                    "ON CONFLICT(id) DO UPDATE SET " +
                    "name = excluded.name, " +
                    "base_url = excluded.base_url, " +
                    "enabled = excluded.enabled, " +
                    "api_key = excluded.api_key",
            ).use { statement ->
                statement.setString(1, name)
                statement.setString(2, baseUrl)
                if (key == null) statement.setNull(3, Types.VARCHAR) else statement.setString(3, key)
                statement.setInt(4, enabledValue)
                statement.executeUpdate()
            }
            connection.prepareStatement(
                "INSERT INTO server_settings (setting_key, int_value) VALUES (?, ?) " +
                    "ON CONFLICT(setting_key) DO UPDATE SET int_value = excluded.int_value",
            ).use { statement ->
                statement.setString(1, IN_USE_KEY)
                // Made of the key that is stored, also when it is the kept one.
                statement.setLong(2, serviceMark(baseUrl, key))
                statement.executeUpdate()
            }
        }
    }

    /** Removes the row, its key and its mark in one transaction. Without a row it does nothing. */
    suspend fun clear() {
        db.transaction<Unit> { connection ->
            connection.prepareStatement("DELETE FROM transcription_service WHERE id = 1").use { statement ->
                statement.executeUpdate()
            }
            connection.prepareStatement("DELETE FROM server_settings WHERE setting_key = ?").use { statement ->
                statement.setString(1, IN_USE_KEY)
                statement.executeUpdate()
            }
        }
    }

    private fun readRow(connection: Connection): StoredTranscriptionService? {
        return connection.prepareStatement(
            "SELECT name, base_url, enabled, api_key FROM transcription_service WHERE id = 1",
        ).use { statement ->
            statement.executeQuery().use { rows ->
                if (rows.next()) {
                    val baseUrl = rows.getString(2)
                    val apiKey: String? = rows.getString(4)
                    val inUse = hasMarkOf(connection, baseUrl, apiKey)
                    StoredTranscriptionService(
                        name = rows.getString(1),
                        baseUrl = baseUrl,
                        enabled = rows.getLong(3) != 0L,
                        apiKey = if (inUse) apiKey else null,
                        inUse = inUse,
                    )
                } else {
                    null
                }
            }
        }
    }

    private fun hasMarkOf(connection: Connection, baseUrl: String, apiKey: String?): Boolean {
        return connection.prepareStatement(
            "SELECT 1 FROM server_settings WHERE setting_key = ? AND int_value = ?",
        ).use { statement ->
            statement.setString(1, IN_USE_KEY)
            statement.setLong(2, serviceMark(baseUrl, apiKey))
            statement.executeQuery().use { rows -> rows.next() }
        }
    }
}

/**
 * One stored row: the configured service and its optional API key. [toString] redacts the key.
 * [inUse] is false for a row without the mark of its server and key; it is the default, so a row counts only when
 * somebody says so.
 */
internal data class StoredTranscriptionService(
    val name: String,
    val baseUrl: String,
    val enabled: Boolean,
    val apiKey: String?,
    val inUse: Boolean = false,
) {

    override fun toString(): String =
        "StoredTranscriptionService(name=$name, baseUrl=$baseUrl, enabled=$enabled, inUse=$inUse, " +
        "apiKey=${if (apiKey == null) "null" else "<redacted>"})"
}
