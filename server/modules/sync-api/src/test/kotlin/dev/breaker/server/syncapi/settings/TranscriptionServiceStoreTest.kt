package dev.breaker.server.syncapi.settings

import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class TranscriptionServiceStoreTest : TempDatabaseTest() {

    private fun newStore(temp: TempDatabase): TranscriptionServiceStore =
        TranscriptionServiceStore(temp.db)

    @Test
    fun `a fresh database ends at version 12 with the transcription_service table`() {
        val temp = openTemp()
        inTransaction(temp) { connection ->
            assertEquals("sync-api: fresh database user_version", 13, TestDatabases.userVersion(connection))
            assertTrue(
                "sync-api: transcription_service table missing",
                TestDatabases.tableNames(connection).contains("transcription_service"),
            )
        }
    }

    @Test
    fun `read on an empty table is null`() {
        val temp = openTemp()
        val store = newStore(temp)
        assertNull("an empty table reads null", runBlocking { store.read() })
    }

    @Test
    fun `write then read round-trips name base url and enabled`() {
        val temp = openTemp()
        val store = newStore(temp)
        runBlocking { store.write("svc", "https://example.com", true, "k1") }
        val read = runBlocking { store.read() }
        assertNotNull("a row exists after the write", read)
        assertEquals("name round-trips", "svc", read?.name)
        assertEquals("base url round-trips", "https://example.com", read?.baseUrl)
        assertEquals("enabled round-trips", true, read?.enabled)
        assertEquals("api key round-trips", "k1", read?.apiKey)
    }

    @Test
    fun `write with enabled false reads false`() {
        val temp = openTemp()
        val store = newStore(temp)
        runBlocking { store.write("svc", "https://example.com", false, "k1") }
        val read = runBlocking { store.read() }
        assertEquals("enabled false round-trips", false, read?.enabled)
    }

    @Test
    fun `write with a null api key keeps the stored key`() {
        val temp = openTemp()
        val store = newStore(temp)
        runBlocking { store.write("svc", "https://example.com", true, "k1") }
        runBlocking { store.write("svc", "https://example.com", true, null) }
        val read = runBlocking { store.read() }
        assertEquals("a null write keeps the stored key", "k1", read?.apiKey)
    }

    @Test
    fun `write with a new api key replaces the stored key`() {
        val temp = openTemp()
        val store = newStore(temp)
        runBlocking { store.write("svc", "https://example.com", true, "old") }
        runBlocking { store.write("svc", "https://example.com", true, "k1") }
        val read = runBlocking { store.read() }
        assertEquals("a new key replaces the stored key", "k1", read?.apiKey)
    }

    @Test
    fun `an empty name is refused by the check`() {
        val temp = openTemp()
        val store = newStore(temp)
        try {
            runBlocking { store.write("", "https://example.com", true, null) }
            throw AssertionError("sync-api: the database accepted an empty name")
        } catch (failure: Exception) {
            assertTrue(
                "sync-api: refused, but not by the CHECK: ${failure.message}",
                failure.message.orEmpty().contains("CHECK", ignoreCase = true),
            )
        }
    }

    @Test
    fun `a closed database makes read and write throw`() {
        val temp = openTemp()
        val store = newStore(temp)
        temp.db.close()
        TestDatabases.expectFailure<IllegalStateException>("read on a closed database") {
            runBlocking { store.read() }
        }
        TestDatabases.expectFailure<IllegalStateException>("write on a closed database") {
            runBlocking { store.write("svc", "https://example.com", true, null) }
        }
    }

    @Test
    fun `toString does not contain the key text`() {
        val stored = StoredTranscriptionService(
            name = "svc",
            baseUrl = "https://example.com",
            enabled = true,
            apiKey = "do-not-print-value",
        )
        val s = stored.toString()
        assertFalse("apiKey must not print: $s", s.contains("do-not-print-value"))
        assertTrue("class name present: $s", s.contains("StoredTranscriptionService"))
        assertTrue("redacted marker present: $s", s.contains("redacted"))
        assertTrue("closing parenthesis present: $s", s.endsWith("apiKey=<redacted>)"))
        assertTrue("name printed: $s", s.contains("svc"))
    }
}
