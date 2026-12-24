package dev.breaker.server.syncapi.db

import java.nio.file.Files
import java.nio.file.Path
import java.sql.SQLException
import java.time.Duration
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import org.sqlite.SQLiteErrorCode

private val logger: Logger = Logger.getLogger("dev.breaker.server.syncapi.oldbytes")

private const val MARK = "old_bytes_cleared"

// The time limit alone does not bound a start, because only the very first part of a rebuild can be stopped. So a
// larger database is not cleared: at the slowest rate measured, 0.42 s per MiB, this size takes 27 s.
private val VACUUM_LIMIT: Duration = Duration.ofSeconds(6)
private const val LARGEST_BYTES: Long = 64L * 1024 * 1024
private const val MIB: Long = 1024 * 1024

/** What the clean-up needs to know about the disk; a test gives its own answers. */
internal interface Disk {
    fun freeIn(folder: Path): Long
}

internal object RealDisk : Disk {
    override fun freeIn(folder: Path): Long = Files.getFileStore(folder).usableSpace
}

/**
 * Clears what was deleted from the database file at [path] while `secure_delete` was off, which stays
 * readable in its free space. Done once per file: the mark is written only after the file is rebuilt and the
 * log is empty. A database over [largest] bytes, too little room, a failure or a rebuild stopped at [limit]
 * never stops the start; the next start tries again. [measure] is the size of the database, .db plus -wal.
 */
internal suspend fun clearOldBytes(
    db: SqliteDatabase,
    path: String,
    disk: Disk = RealDisk,
    limit: Duration = VACUUM_LIMIT,
    largest: Long = LARGEST_BYTES,
    measure: (Path) -> Long = ::sizeOf,
) {
    try {
        val done = db.transaction<Boolean> { connection ->
            connection.prepareStatement("SELECT 1 FROM server_settings WHERE setting_key = ?").use { statement ->
                statement.setString(1, MARK)
                statement.executeQuery().use { it.next() }
            }
        }
        if (done) return
        val file = Path.of(path).toAbsolutePath()
        val size = measure(file)
        if (size > largest) {
            logger.warning(
                "sync-api: old deleted data is not cleared: the database is ${wholeMib(size)} MiB, over the limit " +
                    "of ${wholeMib(largest)} MiB; nothing is wrong with this start",
            )
            return
        }
        if (!hasRoom(file, size, disk)) {
            logger.warning("sync-api: old deleted data is not cleared: too little free disk, it is tried at the next start")
            return
        }
        db.vacuum(limit)
        check(db.truncateLog()) { "sync-api: the write-ahead log is in use" }
        db.transaction<Unit> { connection ->
            connection.prepareStatement("INSERT INTO server_settings (setting_key, int_value) VALUES (?, 1)")
                .use { statement ->
                    statement.setString(1, MARK)
                    statement.executeUpdate()
                }
        }
        // The mark went into the log again; this leaves it empty.
        db.truncateLog()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        if (stoppedByLimit(failure)) {
            logger.warning(
                "sync-api: old deleted data is not cleared: the time limit of ${limit.toSeconds()} s stopped it, " +
                    "it is tried again at the next start",
            )
        } else {
            logger.warning("sync-api: old deleted data is not cleared yet, it is tried again at the next start")
        }
    }
}

// The driver gives the result code of SQLite as the error code; only the time limit interrupts.
private fun stoppedByLimit(failure: Throwable): Boolean =
    failure is SQLException && failure.errorCode == SQLiteErrorCode.SQLITE_INTERRUPT.code

// Rounded up, so that a size just over the limit does not print as the limit.
private fun wholeMib(bytes: Long): Long = (bytes + MIB - 1) / MIB

private fun sizeOf(file: Path): Long {
    val log = file.resolveSibling("${file.fileName}-wal")
    return Files.size(file) + if (Files.exists(log)) Files.size(log) else 0L
}

// SQLite writes the whole new content into the log beside the database.
private fun hasRoom(file: Path, size: Long, disk: Disk): Boolean = disk.freeIn(file.parent) >= size * 12 / 5
