package dev.breaker.dictation.sync

import java.io.File
import java.sql.DriverManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The v5 to v6 migration on a real database: queued rows, the pull cursor and the pending_save
 * markers survive, and the tiny pending_resave table is added empty (client_id alone). MIGRATE_V5_TO_V6
 * is still CREATE_PENDING_RESAVE: no extra step, and CREATE TABLE IF NOT EXISTS runs twice harmlessly.
 *
 * The migration is driven on a RAW JDBC connection and the file is read back through raw JDBC, never
 * through [DesktopSqlite]: DesktopSqlite's init runs CREATE_ALL, which now creates pending_resave
 * whether or not the migrator ran, so opening through it would hide a missing branch. The old stores
 * are built with the raw SQL of their own schema version, so the chain's ALTER statements add the
 * columns that version is missing instead of colliding with a column already there. */
class PendingResaveMigrationTest {

    private var file: File? = null
    private val opened = ArrayList<AutoCloseable>()
    private val files = ArrayList<File>()

    @Before
    fun createFile() {
        file = File.createTempFile("android-sync-s3-resave-migrate", ".db")
    }

    @After
    fun closeAndDeleteFile() {
        try {
            opened.forEach { it.close() }
        } finally {
            for (f in files) {
                deletePath(f.absolutePath)
            }
            val path = file?.path
            if (path != null) {
                deletePath(path)
            }
        }
    }

    private fun deletePath(path: String) {
        for (suffix in listOf("", "-journal", "-wal", "-shm")) {
            File(path + suffix).delete()
        }
    }

    private fun raw(path: String): java.sql.Connection =
        DriverManager.getConnection("jdbc:sqlite:" + path)

    private fun tableNames(c: java.sql.Connection): Set<String> {
        c.createStatement().use { statement ->
            val rs = statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'")
            val names = mutableSetOf<String>()
            while (rs.next()) names.add(rs.getString(1))
            return names
        }
    }

    private fun columnNames(c: java.sql.Connection, table: String): Set<String> {
        c.createStatement().use { statement ->
            val rs = statement.executeQuery("PRAGMA table_info($table)")
            val names = mutableSetOf<String>()
            while (rs.next()) names.add(rs.getString("name"))
            return names
        }
    }

    private fun rowCount(c: java.sql.Connection, table: String): Int {
        c.createStatement().use { statement ->
            val rs = statement.executeQuery("SELECT COUNT(*) FROM $table")
            rs.next()
            return rs.getInt(1)
        }
    }

    private fun queuedIds(c: java.sql.Connection): List<String> {
        c.createStatement().use { statement ->
            val rs = statement.executeQuery("SELECT client_id FROM " + SyncQueueSql.TABLE_QUEUE + " ORDER BY seq")
            val ids = mutableListOf<String>()
            while (rs.next()) ids.add(rs.getString(1))
            return ids
        }
    }

    private fun pendingSaveIds(c: java.sql.Connection): List<String> {
        c.createStatement().use { statement ->
            val rs = statement.executeQuery("SELECT client_id FROM " + SyncQueueSql.TABLE_PENDING_SAVE + " ORDER BY client_id")
            val ids = mutableListOf<String>()
            while (rs.next()) ids.add(rs.getString(1))
            return ids
        }
    }

    private fun pendingResaveIds(c: java.sql.Connection): List<String> {
        c.createStatement().use { statement ->
            val rs = statement.executeQuery("SELECT client_id FROM " + SyncQueueSql.TABLE_PENDING_RESAVE + " ORDER BY client_id")
            val ids = mutableListOf<String>()
            while (rs.next()) ids.add(rs.getString(1))
            return ids
        }
    }

    private fun rawCursor(c: java.sql.Connection): String? {
        c.createStatement().use { statement ->
            val rs = statement.executeQuery("SELECT next_cursor FROM " + SyncQueueSql.TABLE_PULL_CURSOR + " WHERE id = 1")
            return if (rs.next()) rs.getString(1) else null
        }
    }

    /** The queue table at schema version 5: queue (kind and parked_reason), the cursor and pending_save. */
    private fun createQueueV5(c: java.sql.Connection) {
        c.createStatement().use { statement ->
            statement.execute(SyncQueueSql.CREATE_QUEUE)
            statement.execute(SyncQueueSql.CREATE_PULL_CURSOR)
            statement.execute(SyncQueueSql.CREATE_PENDING_SAVE)
        }
    }

    /** The queue table at schema version 4: queue (kind and parked_reason) and the cursor. */
    private fun createQueueV4(c: java.sql.Connection) {
        c.createStatement().use { statement ->
            statement.execute(SyncQueueSql.CREATE_QUEUE)
            statement.execute(SyncQueueSql.CREATE_PULL_CURSOR)
        }
    }

    /** The queue table at schema version 3: parked_reason present, no kind, plus the cursor table. */
    private fun createQueueV3(c: java.sql.Connection) {
        c.createStatement().use { statement -> statement.execute(
            "CREATE TABLE IF NOT EXISTS " + SyncQueueSql.TABLE_QUEUE + " (" +
                "seq INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "client_id TEXT NOT NULL UNIQUE, " +
                "text TEXT NOT NULL, " +
                "source TEXT NOT NULL, " +
                "model TEXT NOT NULL, " +
                "duration_ms INTEGER NOT NULL, " +
                "created_at INTEGER NOT NULL, " +
                "parked_reason TEXT" +
            ")"
        )}
        c.createStatement().use { statement -> statement.execute(SyncQueueSql.CREATE_PULL_CURSOR) }
    }

    /** The queue table at schema version 2: parked_reason present, no kind, no cursor yet. */
    private fun createQueueV2(c: java.sql.Connection) {
        c.createStatement().use { statement -> statement.execute(
            "CREATE TABLE IF NOT EXISTS " + SyncQueueSql.TABLE_QUEUE + " (" +
                "seq INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "client_id TEXT NOT NULL UNIQUE, " +
                "text TEXT NOT NULL, " +
                "source TEXT NOT NULL, " +
                "model TEXT NOT NULL, " +
                "duration_ms INTEGER NOT NULL, " +
                "created_at INTEGER NOT NULL, " +
                "parked_reason TEXT" +
            ")"
        )}
    }

    /** The queue table at schema version 1: no parked_reason, no kind, no cursor. */
    private fun createQueueV1(c: java.sql.Connection) {
        c.createStatement().use { statement -> statement.execute(
            "CREATE TABLE IF NOT EXISTS " + SyncQueueSql.TABLE_QUEUE + " (" +
                "seq INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "client_id TEXT NOT NULL UNIQUE, " +
                "text TEXT NOT NULL, " +
                "source TEXT NOT NULL, " +
                "model TEXT NOT NULL, " +
                "duration_ms INTEGER NOT NULL, " +
                "created_at INTEGER NOT NULL" +
            ")"
        )}
    }

    private fun insertRow(c: java.sql.Connection, id: String, text: String, source: String, model: String, durationMs: Long, createdAtMs: Long) {
        c.prepareStatement(
            "INSERT INTO " + SyncQueueSql.TABLE_QUEUE +
                " (client_id, text, source, model, duration_ms, created_at) VALUES (?, ?, ?, ?, ?, ?)"
        ).use { statement ->
            statement.setString(1, id)
            statement.setString(2, text)
            statement.setString(3, source)
            statement.setString(4, model)
            statement.setLong(5, durationMs)
            statement.setLong(6, createdAtMs)
            statement.executeUpdate()
        }
    }

    private fun insertDeleteRow(c: java.sql.Connection, id: String) {
        c.prepareStatement(
            "INSERT INTO " + SyncQueueSql.TABLE_QUEUE +
                " (client_id, text, source, model, duration_ms, created_at, kind) VALUES (?, ?, ?, ?, ?, ?, ?)"
        ).use { statement ->
            statement.setString(1, id)
            statement.setString(2, "")
            statement.setString(3, "local")
            statement.setString(4, "")
            statement.setLong(5, 0L)
            statement.setLong(6, 0L)
            statement.setString(7, SyncQueueSql.KIND_DELETE)
            statement.executeUpdate()
        }
    }

    private fun saveCursor(c: java.sql.Connection, token: String) {
        c.prepareStatement(SyncQueueSql.SAVE_PULL_CURSOR).use { statement ->
            statement.setString(1, token)
            statement.executeUpdate()
        }
    }

    private fun markPendingSave(c: java.sql.Connection, id: String, runToken: Long) {
        c.prepareStatement(SyncQueueSql.MARK_PENDING_SAVE).use { statement ->
            statement.setString(1, id)
            statement.setLong(2, System.currentTimeMillis())
            statement.setLong(3, runToken)
            statement.executeUpdate()
        }
    }

    private fun markResave(c: java.sql.Connection, id: String) {
        c.prepareStatement(SyncQueueSql.MARK_PENDING_RESAVE).use { statement ->
            statement.setString(1, id)
            statement.executeUpdate()
        }
    }

    /** (a) A v5 store with a save row, a delete row, the cursor and a pending_save marker, migrated to
     * v6 through the real dispatch: every row survives and the empty pending_resave table is added. */
    @Test
    fun `v5 to v6 keeps queue rows the pull cursor and the pending save markers and adds empty pending resave`() {
        val f = File.createTempFile("android-sync-s3-upgrade-v5-to-v6", ".db")
        files.add(f)
        val setup = raw(f.absolutePath)
        opened.add(setup)
        createQueueV5(setup)
        insertRow(setup, clientId(1), "first text", "local", "small.en", 1_200L, 100L)
        insertDeleteRow(setup, clientId(2))
        saveCursor(setup, "cursor-token")
        markPendingSave(setup, clientId(3), 7L)
        setup.close()

        val raw = raw(f.absolutePath)
        opened.add(raw)
        runOnUpgrade({ sql -> raw.createStatement().use { it.execute(sql) } }, 5, 6)

        assertTrue("android_sync: 5->6 added the pending_resave table", SyncQueueSql.TABLE_PENDING_RESAVE in tableNames(raw))
        assertTrue("android_sync: 5->6 pending_resave has client_id",
            "client_id" in columnNames(raw, SyncQueueSql.TABLE_PENDING_RESAVE))
        assertEquals("android_sync: 5->6 pending_resave is empty", 0, rowCount(raw, SyncQueueSql.TABLE_PENDING_RESAVE))
        assertEquals("android_sync: 5->6 kept both queue rows",
            listOf(clientId(1), clientId(2)), queuedIds(raw))
        assertEquals("android_sync: 5->6 kept the pull cursor", "cursor-token", rawCursor(raw))
        assertEquals("android_sync: 5->6 kept the pending_save marker",
            listOf(clientId(3)), pendingSaveIds(raw))
        raw.close()
    }

    /** (b) IDEMPOTENT: run 5 to 6 twice, then mark an id and run a third time. No exception, the rows
     * are still intact and the marked id is STILL there: an upgrade never clears a mark. */
    @Test
    fun `v5 to v6 run twice then a mark survives a third run`() {
        val f = File.createTempFile("android-sync-s3-idempotent", ".db")
        files.add(f)
        val setup = raw(f.absolutePath)
        opened.add(setup)
        createQueueV5(setup)
        insertRow(setup, clientId(1), "first text", "local", "small.en", 1_200L, 100L)
        saveCursor(setup, "cursor-token")
        setup.close()

        val raw = raw(f.absolutePath)
        opened.add(raw)
        runOnUpgrade({ sql -> raw.createStatement().use { it.execute(sql) } }, 5, 6)
        runOnUpgrade({ sql -> raw.createStatement().use { it.execute(sql) } }, 5, 6)

        markResave(raw, "marked-id")
        runOnUpgrade({ sql -> raw.createStatement().use { it.execute(sql) } }, 5, 6)

        assertEquals("android_sync: idempotent 5->6 kept the queue row",
            listOf(clientId(1)), queuedIds(raw))
        assertEquals("android_sync: idempotent 5->6 kept the pull cursor", "cursor-token", rawCursor(raw))
        assertTrue("android_sync: idempotent 5->6 the marked id is still there",
            "marked-id" in pendingResaveIds(raw))
        raw.close()
    }

    /** (c) A v4 store migrated to v6 through the real dispatch keeps its rows and adds the empty table. */
    @Test
    fun `v4 to v6 keeps queue rows and adds empty pending resave`() {
        chainTest(4)
    }

    /** (c) A v3 store migrated to v6 through the real dispatch keeps its rows and adds the empty table. */
    @Test
    fun `v3 to v6 keeps queue rows and adds empty pending resave`() {
        chainTest(3)
    }

    /** (c) A v2 store migrated to v6 through the real dispatch keeps its rows and adds the empty table. */
    @Test
    fun `v2 to v6 keeps queue rows and adds empty pending resave`() {
        chainTest(2)
    }

    /** (c) A v1 store migrated to v6 through the real dispatch keeps its rows and adds the empty table. */
    @Test
    fun `v1 to v6 keeps queue rows and adds empty pending resave`() {
        chainTest(1)
    }

    /** Builds a store at schema version [from] with its own raw schema, queues two rows, migrates to 6
     * through the real dispatch and asserts the rows survive and the empty pending_resave table is added. */
    private fun chainTest(from: Int) {
        val f = File.createTempFile("android-sync-s3-upgrade-v$from-to-v6", ".db")
        files.add(f)
        val setup = raw(f.absolutePath)
        opened.add(setup)
        when (from) {
            1 -> createQueueV1(setup)
            2 -> createQueueV2(setup)
            3 -> createQueueV3(setup)
            else -> createQueueV4(setup)
        }
        insertRow(setup, clientId(1), "first text", "local", "small.en", 1_200L, 100L)
        insertRow(setup, clientId(2), "second text", "server", "large-v3", 4_500L, 200L)
        setup.close()

        val raw = raw(f.absolutePath)
        opened.add(raw)
        runOnUpgrade({ sql -> raw.createStatement().use { it.execute(sql) } }, from, 6)

        assertTrue("android_sync: $from->6 added the pending_resave table",
            SyncQueueSql.TABLE_PENDING_RESAVE in tableNames(raw))
        assertEquals("android_sync: $from->6 pending_resave is empty", 0, rowCount(raw, SyncQueueSql.TABLE_PENDING_RESAVE))
        assertEquals("android_sync: $from->6 kept both queue rows",
            listOf(clientId(1), clientId(2)), queuedIds(raw))
        raw.close()
    }

    /** (d) RAW-FILE proof (no DesktopSqlite, no twin): after runOnUpgrade(5,6) alone, a raw JDBC
     * connection sees pending_resave in sqlite_master. DesktopSqlite's init runs CREATE_ALL, so opening
     * through it would create the table whether or not the migrator ran; this test never opens through it.
     * Kills the "5 to 6 branch does nothing" mutant on the real file, by assertion name. */
    @Test
    fun `v5 to v6 on the raw file creates pending resave before any twin touches it`() {
        val f = File.createTempFile("android-sync-s3-raw-v5-to-v6", ".db")
        files.add(f)
        val setup = raw(f.absolutePath)
        opened.add(setup)
        createQueueV5(setup)
        insertRow(setup, clientId(1), "first text", "local", "small.en", 1_200L, 100L)
        setup.close()

        val raw = raw(f.absolutePath)
        opened.add(raw)
        runOnUpgrade({ sql -> raw.createStatement().use { it.execute(sql) } }, 5, 6)

        assertTrue("android_sync: raw file after runOnUpgrade(5,6) alone has pending_resave",
            SyncQueueSql.TABLE_PENDING_RESAVE in tableNames(raw))
        assertEquals("android_sync: raw pending_resave is empty after the migration",
            0, rowCount(raw, SyncQueueSql.TABLE_PENDING_RESAVE))
        raw.close()
    }
}