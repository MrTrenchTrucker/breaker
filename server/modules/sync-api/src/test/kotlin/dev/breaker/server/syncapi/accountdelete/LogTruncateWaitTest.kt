package dev.breaker.server.syncapi.accountdelete

import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import java.sql.DriverManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How long the truncate of the write-ahead log keeps the one database lane. */
internal class LogTruncateWaitTest : TempDatabaseTest() {

    @Test(timeout = 30_000)
    fun `a held log is waited for shortly and the usual wait is back`() {
        val temp = openTemp()
        DriverManager.getConnection("jdbc:sqlite:${temp.file}").use { reader ->
            reader.createStatement().use { it.execute("BEGIN") }
            reader.createStatement().use { it.executeQuery("SELECT count(*) FROM accounts").use { rows -> rows.next() } }
            // A row in the log, so that there is something the reader holds back.
            inTransaction(temp) { connection ->
                connection.createStatement().use {
                    it.execute("INSERT INTO server_settings (setting_key, int_value) VALUES ('for-this-test', 1)")
                }
            }
            val start = System.nanoTime()
            assertFalse(runBlocking { temp.db.truncateLog() })
            val millis = (System.nanoTime() - start) / 1_000_000
            assertTrue("waited $millis ms", millis < 3000)
        }
        assertEquals(5000L, inTransaction(temp) { TestDatabases.longs(it, "PRAGMA busy_timeout").single() })
    }
}
