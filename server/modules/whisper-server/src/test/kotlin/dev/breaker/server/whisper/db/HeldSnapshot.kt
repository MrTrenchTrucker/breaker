package dev.breaker.server.whisper.db

import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager

/**
 * A second connection that holds a read snapshot of the database file, the way a slow reader does.
 * While it is held, a TRUNCATE checkpoint cannot finish, so the frames written after the snapshot stay
 * in the -wal file. [release] commits the snapshot and closes the connection.
 */
internal object HeldSnapshot {
    fun open(file: Path): Connection {
        val reader = DriverManager.getConnection("jdbc:sqlite:$file")
        try {
            reader.executeStatement("BEGIN")
            // A read inside the transaction takes the snapshot, and the snapshot is kept until COMMIT.
            TestDatabases.longs(reader, "SELECT count(*) FROM jobs")
        } catch (failure: Throwable) {
            reader.close()
            throw failure
        }
        return reader
    }

    fun release(reader: Connection) {
        try {
            reader.executeStatement("COMMIT")
        } finally {
            reader.close()
        }
    }
}
